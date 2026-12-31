#!/usr/bin/env bash
# Gives the Provider Portal its own broker login and the topics it shares with the Customer Portal.
# Run kafka.sh first. It is safe to run again, and a new password replaces the old one.
# The Provider Portal gets access last, once it is certain that it starts with new requests.
# PROVIDER_PORTAL_BACKLOG=skip or keep decides about a consumer group that already has requests waiting.
# "provider-portal.sh remove" takes the login and its permissions away and keeps the topics.
set -euo pipefail
# Without this a failed question inside $(...) would look like an empty answer.
shopt -s inherit_errexit
umask 077
action=${1:-add}
if [[ "$action" == add ]]; then
  : "${PROVIDER_PORTAL_KAFKA_PASSWORD:?set a password for the Provider Portal}"
  [[ "$PROVIDER_PORTAL_KAFKA_PASSWORD" =~ ^[A-Za-z0-9_-]{16,}$ ]] || {
    echo 'Use at least 16 letters, digits, - or _ for the Provider Portal password' >&2
    exit 1
  }
  backlog=${PROVIDER_PORTAL_BACKLOG:-}
  [[ "$backlog" =~ ^(skip|keep)?$ ]] || {
    echo 'PROVIDER_PORTAL_BACKLOG must be skip or keep' >&2
    exit 1
  }
elif [[ "$action" != remove ]]; then
  echo 'Usage: provider-portal.sh [remove]' >&2
  exit 1
fi

config=$(mktemp)
finish() {
  local status=$?
  rm -f "$config"
  if ((status)) && [[ "$action" == remove ]]; then
    echo 'The removal did not finish, so the Provider Portal may still have access. Run it again.' >&2
  fi
}
trap finish EXIT
login() {
  cat > "$config" <<EOF
security.protocol=SASL_SSL
ssl.truststore.type=PEM
ssl.truststore.location=/tls/ca.crt
sasl.mechanism=$1
sasl.jaas.config=$2 required username="$3" password="$4";
request.timeout.ms=30000
default.api.timeout.ms=45000
EOF
}
kafka() {
  local tool=$1
  shift
  "/opt/kafka/bin/kafka-$tool.sh" --bootstrap-server kafka:9092 --command-config "$config" "$@"
}
allow() {
  local principal=$1 operation=$2
  shift 2
  kafka acls --add --allow-principal "User:$principal" --operation "$operation" --operation Describe "$@"
}

login PLAIN org.apache.kafka.common.security.plain.PlainLoginModule admin "$DATA_ADMIN_PASSWORD"
if [[ "$action" == remove ]]; then
  # Each answer is stored first, because a failed question must stop the script and not look empty.
  # The broker checks permissions on every request, so this also stops a client that is connected.
  permissions=$(kafka acls --list --principal User:provider-portal)
  while read -r type name pattern; do
    if [[ -z "$type" ]]; then continue; fi
    operations=(--operation Read --operation Describe)
    if [[ "$type" == TOPIC ]]; then operations+=(--operation Write); fi
    kafka acls --remove --force --allow-principal User:provider-portal "${operations[@]}" \
      "--${type,,}" "$name" --resource-pattern-type "${pattern,,}" >/dev/null </dev/null
  done <<< "$(sed -n 's/.*resourceType=\([A-Z]*\), name=\([^,]*\), patternType=\([A-Z]*\).*/\1 \2 \3/p' \
    <<< "$permissions")"
  permissions=$(kafka acls --list --principal User:provider-portal)
  if [[ "$permissions" == *"(principal=User:provider-portal,"* ]]; then
    echo 'The Provider Portal still has permissions' >&2
    exit 1
  fi
  credentials=$(kafka configs --describe --entity-type users --entity-name provider-portal)
  if [[ "$credentials" == *SCRAM* ]]; then
    kafka configs --alter --entity-type users --entity-name provider-portal \
      --delete-config SCRAM-SHA-512 >/dev/null
    credentials=$(kafka configs --describe --entity-type users --entity-name provider-portal)
  fi
  if [[ "$credentials" == *SCRAM* ]]; then
    echo 'The Provider Portal still has its login' >&2
    exit 1
  fi
  echo 'The Provider Portal login is removed.'
  exit 0
fi

# Event suggestions are left out until PP has a consumer for them. Its group would otherwise start at
# the oldest request. Add the topics here together with a settle line for that group.
requests=(rs.cp.pp.{room-search,provider-rooms,booking-{quote,create,status,cancel}}.request
  rs.cp.pp.payment-settlement)
answers=(rs.cp.pp.{rating-statistics,public-reviews}.reply)
reads=("${requests[@]}" "${answers[@]}")
dead=("${requests[@]/%/.dlq}")
writes=(rs.pp.cp.{room-search,provider-rooms,booking-{quote,create,status,cancel}}.reply
  rs.pp.cp.booking-outcome rs.pp.cp.{rating-statistics,public-reviews}.request)
# Only a fully established login may take the password-only path. An incomplete
# or unexpected permission/credential state needs an operator to reconcile it;
# never grant further permissions or move offsets in that state.
permissions=$(kafka acls --list --principal User:provider-portal 2>&1) || { echo 'Cannot verify Provider Portal permissions.' >&2; exit 1; }
credentials=$(kafka configs --describe --entity-type users --entity-name provider-portal 2>&1) || { echo 'Cannot verify Provider Portal credential.' >&2; exit 1; }
expected_permissions=$(
  for topic in "${reads[@]}"; do printf 'TOPIC %s LITERAL READ\nTOPIC %s LITERAL DESCRIBE\n' "$topic" "$topic"; done
  for topic in "${dead[@]}" "${writes[@]}"; do printf 'TOPIC %s LITERAL WRITE\nTOPIC %s LITERAL DESCRIBE\n' "$topic" "$topic"; done
  printf 'GROUP pp- PREFIXED READ\nGROUP pp- PREFIXED DESCRIBE\n'
)
actual_permissions=$(awk '
  /^[[:space:]]*$/ { next }
  /^Current ACLs for resource `ResourcePattern\(/ {
    if (key && !entries) exit 1
    entries=0
    resource=$0
    sub(/^Current ACLs for resource `ResourcePattern\(resourceType=/, "", resource)
    sub(/\)`:[[:space:]]*$/, "", resource)
    if (split(resource, fields, ", ") != 3 || fields[2] !~ /^name=/ || fields[3] !~ /^patternType=/) exit 1
    key=fields[1] " " substr(fields[2], 6) " " substr(fields[3], 13)
    if (seen[key]++) exit 1
    next
  }
  /^[[:space:]]*\(principal=User:provider-portal, host=\*, operation=[A-Z]+, permissionType=ALLOW\)[[:space:]]*$/ {
    if (!key) exit 1
    operation=$0
    sub(/^.*operation=/, "", operation)
    sub(/, permissionType=ALLOW\)[[:space:]]*$/, "", operation)
    entries++
    print key, operation
    next
  }
  { exit 1 }
  END { if (key && !entries) exit 1 }
' <<< "$permissions") || { echo 'Cannot verify Provider Portal permissions; stop and reconcile the login.' >&2; exit 1; }
credential_state=absent
credential_lines=0
while IFS= read -r line; do
  [[ -z "$line" ]] && continue
  ((++credential_lines == 1)) || { echo 'Cannot verify Provider Portal credential.' >&2; exit 1; }
  case "$line" in
    "SCRAM credential configs for user-principal 'provider-portal' are SCRAM-SHA-512=iterations=8192") credential_state=present ;;
    "Error retrieving SCRAM credential configs for user-principal 'provider-portal': ExecutionException: org.apache.kafka.common.errors.ResourceNotFoundException:"*) ;;
    *) echo 'Cannot verify Provider Portal credential; stop and reconcile the login.' >&2; exit 1 ;;
  esac
done <<< "$credentials"
has_access=''
if [[ -n "$actual_permissions" || "$credential_state" == present ]]; then
  if [[ "$credential_state" != present || "$(sort <<< "$actual_permissions")" != "$(sort <<< "$expected_permissions")" ]]; then
    echo 'Incomplete or unexpected Provider Portal login; stop and reconcile it before retrying.' >&2
    exit 1
  fi
  has_access=yes
fi

for topic in "${reads[@]}" "${dead[@]}" "${writes[@]}"; do
  kafka topics --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done

# consumer-groups prints its errors and still exits with 0.
groups() {
  local answer
  answer=$(kafka consumer-groups "$@" 2>&1) || { echo "$answer" >&2; return 1; }
  if [[ "$answer" == *Error:* ]]; then
    echo "$answer" >&2
    return 1
  fi
  echo "$answer"
}
group_state() {
  local answer
  answer=$(groups --list --state)
  awk -v group="$1" '$1 == group { print $NF }' <<< "$answer"
}
# Prints "topic partition saved newest" only when the broker's latest-offset response matches its complete inventory.
# A position that was never saved is "-". An incomplete or malformed broker reply is not a missing saved position.
positions() {
  local group=$1 state=$2 topic described inventory='' partitions newest saved=''
  shift 2
  for topic in "$@"; do
    described=$(kafka topics --describe --topic "$topic") || return 1
    partitions=$(awk -v topic="$topic" '
      $1 == "Topic:" && $2 == topic {
        for (i = 3; i <= NF; i++) {
          if ($i == "PartitionCount:") { if (++summaries != 1 || $(i+1) !~ /^[1-9][0-9]*$/) bad=1; count=$(i+1) }
          if ($i == "Partition:") { part=$(i+1); if (part !~ /^(0|[1-9][0-9]*)$/ || seen[part]++) bad=1; else total++ }
        }
      }
      END {
        if (bad || summaries != 1 || total != count) exit 1
        for (part in seen) if (part+0 >= count+0) exit 1
        for (part in seen) print topic, part
      }
    ' <<< "$described") || { echo "Incomplete or invalid partition inventory for $topic" >&2; return 1; }
    inventory+="$partitions"$'\n'
  done
  newest=$(kafka get-offsets --time latest --topic "$(IFS='|'; echo "$*")") || return 1
  if [[ -n "$state" ]]; then saved=$(groups --describe --offsets --group "$group") || return 1; fi
  awk -v group="$group" '
    FILENAME == ARGV[1] { if (NF == 2) expected[$1 " " $2]=1; next }
    FILENAME == ARGV[2] {
      if ($1 == group && ($2 " " $3) in expected) {
        key=$2 " " $3; if (key in saved || $4 !~ /^(-|[0-9]+)$/) bad=1; saved[key]=$4
      }
      next
    }
    {
      if (split($0, end, ":") != 3) { bad=1; next }
      key=end[1] " " end[2]
      if (!(key in expected) || key in latest || end[3] !~ /^[0-9]+$/) { bad=1; next }
      latest[key]=end[3]
    }
    END {
      for (key in expected) if (!(key in latest)) bad=1
      if (bad) { print "Incomplete or invalid partition offsets" > "/dev/stderr"; exit 1 }
      for (key in expected) print key, (key in saved ? saved[key] : "-"), latest[key]
    }
  ' <(printf '%s' "$inventory") <(echo "$saved") <(echo "$newest")
}

# PP's clients start at the oldest message when a position is missing, and would then answer requests
# from before they joined. So every position is saved and checked while PP still has no access.
settle() {
  local group=$1 state now missing waiting move
  shift
  state=$(group_state "$group")
  now=$(positions "$group" "$state" "$@")
  missing=$(awk '$3 == "-"' <<< "$now")
  waiting=$(awk '$3 != "-" && $3 != $4' <<< "$now")
  # A Provider Portal that already works keeps its place. This run may only change the password.
  if [[ -n "$has_access" ]]; then
    if [[ -z "$missing" ]]; then return 0; fi
    echo "Stop and reconcile the established group's missing positions before rotating its password: $group" >&2
    return 1
  fi
  if [[ -n "$state" && "$state" != Empty && "$state" != Dead ]]; then
    echo "The group $group is in use. Stop the Provider Portal's services and run this again." >&2
    return 1
  fi
  if [[ -n "$state" && -n "$missing$waiting" && -z "$backlog" ]]; then
    echo "The group $group already exists and is not at the newest message (topic, partition, saved, newest):" >&2
    printf '%s\n' "$missing" "$waiting" | sed '/^$/d' >&2
    echo 'Set PROVIDER_PORTAL_BACKLOG=skip to drop what waits, or keep to let the Provider Portal answer it.' >&2
    return 1
  fi
  move=$missing
  if [[ "$backlog" == skip ]]; then move=$now; fi
  if [[ -n "$move" ]]; then
    mapfile -t move < <(awk '{ print "--topic=" $1 ":" $2 }' <<< "$move")
    groups --reset-offsets --to-latest --execute --group "$group" "${move[@]}" >/dev/null
  fi

  state=$(group_state "$group")
  now=$(positions "$group" "$state" "$@")
  missing=$(awk '$3 == "-"' <<< "$now")
  waiting=$(awk '$3 != "-" && $3 != $4' <<< "$now")
  if [[ -n "$missing" ]]; then
    printf 'The group %s has no saved position for:\n%s\n' "$group" "$missing" >&2
    return 1
  fi
  if [[ -n "$waiting" && "$backlog" != keep ]]; then
    printf 'Requests for the group %s still arrive. Stop new bookings and run this again:\n%s\n' "$group" "$waiting" >&2
    return 1
  fi
}
settle pp-booking rs.cp.pp.{booking-{quote,create,status,cancel}.request,payment-settlement}
settle pp-property rs.cp.pp.{room-search,provider-rooms}.request

# kafka.sh already covers Commerce.
allow discovery Write --topic rs.cp.pp.room-search.request --topic rs.cp.pp.provider-rooms.request
allow discovery Read --topic rs.pp.cp.room-search.reply --topic rs.pp.cp.provider-rooms.reply
allow review Write --topic rs.cp.pp.rating-statistics.reply --topic rs.cp.pp.public-reviews.reply
allow review Read --topic rs.pp.cp.rating-statistics.request --topic rs.pp.cp.public-reviews.request

allow provider-portal Read "${reads[@]/#/--topic=}"
allow provider-portal Write "${dead[@]/#/--topic=}" "${writes[@]/#/--topic=}"
# The names of its consumer groups start with pp-: pp-booking, pp-property and pp-property-ratings-<id>.
allow provider-portal Read --resource-pattern-type prefixed --group pp-

kafka configs --alter --entity-type users --entity-name provider-portal \
  --add-config "SCRAM-SHA-512=[iterations=8192,password=$PROVIDER_PORTAL_KAFKA_PASSWORD]" >/dev/null

# Check with the new login: it sees exactly the shared topics and none of the internal ones.
login SCRAM-SHA-512 org.apache.kafka.common.security.scram.ScramLoginModule provider-portal \
  "$PROVIDER_PORTAL_KAFKA_PASSWORD"
expected=$(printf '%s\n' "${reads[@]}" "${dead[@]}" "${writes[@]}" | sort)
visible=$(kafka topics --list | sort)
if [[ "$visible" != "$expected" ]]; then
  echo 'The Provider Portal login does not see exactly the shared topics:' >&2
  diff <(echo "$expected") <(echo "$visible") >&2 || true
  exit 1
fi
echo 'The Provider Portal login is ready.'
