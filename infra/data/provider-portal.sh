#!/usr/bin/env bash
# Gives the Provider Portal its own broker login and the topics it shares with the Customer Portal.
# Run kafka.sh first. It is safe to run again, and a new password replaces the old one.
# "provider-portal.sh remove" takes the login and its permissions away and keeps the topics.
set -euo pipefail
umask 077
action=${1:-add}
if [[ "$action" == add ]]; then
  : "${PROVIDER_PORTAL_KAFKA_PASSWORD:?set a password for the Provider Portal}"
  [[ "$PROVIDER_PORTAL_KAFKA_PASSWORD" =~ ^[A-Za-z0-9_-]{16,}$ ]] || {
    echo 'Use at least 16 letters, digits, - or _ for the Provider Portal password' >&2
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

kafka configs --alter --entity-type users --entity-name provider-portal \
  --add-config "SCRAM-SHA-512=[iterations=8192,password=$PROVIDER_PORTAL_KAFKA_PASSWORD]" >/dev/null

requests=(rs.cp.pp.{room-search,provider-rooms,event-suggestion,booking-{quote,create,status,cancel}}.request
  rs.cp.pp.payment-settlement)
answers=(rs.cp.pp.{rating-statistics,public-reviews}.reply)
reads=("${requests[@]}" "${answers[@]}")
dead=("${requests[@]/%/.dlq}")
writes=(rs.pp.cp.{room-search,provider-rooms,event-suggestion,booking-{quote,create,status,cancel}}.reply
  rs.pp.cp.booking-outcome rs.pp.cp.{rating-statistics,public-reviews}.request)
for topic in "${reads[@]}" "${dead[@]}" "${writes[@]}"; do
  kafka topics --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done

allow provider-portal Read "${reads[@]/#/--topic=}"
allow provider-portal Write "${dead[@]/#/--topic=}" "${writes[@]/#/--topic=}"
# The names of its consumer groups start with pp-: pp-booking, pp-property and pp-property-ratings-<id>.
allow provider-portal Read --resource-pattern-type prefixed --group pp-

# Requests from before the Provider Portal joined are old news. Without this it would answer them all.
groups=$(kafka consumer-groups --list)
start_at_latest() {
  local group=$1
  shift
  if ! grep -Fxq -- "$group" <<< "$groups"; then
    kafka consumer-groups --reset-offsets --to-latest --execute --group "$group" \
      "${@/#/--topic=}" >/dev/null
  fi
}
start_at_latest pp-booking rs.cp.pp.{booking-{quote,create,status,cancel}.request,payment-settlement}
start_at_latest pp-property rs.cp.pp.{room-search,provider-rooms}.request

# kafka.sh already covers Commerce.
allow discovery Write --topic rs.cp.pp.room-search.request --topic rs.cp.pp.provider-rooms.request
allow discovery Read --topic rs.pp.cp.room-search.reply --topic rs.pp.cp.provider-rooms.reply
allow event Write --topic rs.cp.pp.event-suggestion.request
allow event Read --topic rs.pp.cp.event-suggestion.reply
allow review Write --topic rs.cp.pp.rating-statistics.reply --topic rs.cp.pp.public-reviews.reply
allow review Read --topic rs.pp.cp.rating-statistics.request --topic rs.pp.cp.public-reviews.request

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
