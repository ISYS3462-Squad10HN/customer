#!/usr/bin/env bash
# Testing only: creates the CP-PP topics and the login of the synthetic Provider Portal.
# Never run this against Production. The real Provider Portal owns its own login there.
set -euo pipefail
umask 077
: "${FIXTURE_PROVIDER_KAFKA_PASSWORD:?set a new password for the provider fixture}"
[[ "$FIXTURE_PROVIDER_KAFKA_PASSWORD" =~ ^[A-Za-z0-9_-]{16,}$ ]] || {
  echo 'Use at least 16 letters, digits, - or _ for the provider fixture password' >&2
  exit 1
}

config=$(mktemp)
trap 'rm -f "$config"' EXIT
cat > "$config" <<CONFIG
security.protocol=SASL_SSL
ssl.truststore.type=PEM
ssl.truststore.location=/tls/ca.crt
sasl.mechanism=PLAIN
sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required username="admin" password="$DATA_ADMIN_PASSWORD";
request.timeout.ms=30000
default.api.timeout.ms=45000
CONFIG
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

kafka configs --alter --entity-type users --entity-name pp-fixture \
  --add-config "SCRAM-SHA-512=[iterations=8192,password=$FIXTURE_PROVIDER_KAFKA_PASSWORD]" >/dev/null
requests=()
replies=()
for operation in room-search provider-rooms; do
  requests+=(--topic "rs.cp.pp.$operation.request")
  replies+=(--topic "rs.pp.cp.$operation.reply")
  for topic in "rs.cp.pp.$operation.request" "rs.pp.cp.$operation.reply"; do
    # CP gives up on a request within seconds. One hour of history is enough to investigate.
    kafka topics --create --if-not-exists --topic "$topic" --partitions 1 --replication-factor 1 \
      --config retention.ms=3600000
  done
done
allow discovery Write "${requests[@]}"
allow discovery Read "${replies[@]}"
allow pp-fixture Read "${requests[@]}"
allow pp-fixture Write "${replies[@]}"
allow pp-fixture Read --group roomscanner.pp.fixture

# Event suggestions. Event retries for minutes, so both topics keep one day.
for topic in rs.cp.pp.event-suggestion.request rs.pp.cp.event-suggestion.reply; do
  kafka topics --create --if-not-exists --topic "$topic" --partitions 1 --replication-factor 1 \
    --config retention.ms=86400000
done
allow event Write --topic rs.cp.pp.event-suggestion.request
allow event Read --topic rs.pp.cp.event-suggestion.reply
allow pp-fixture Read --topic rs.cp.pp.event-suggestion.request
allow pp-fixture Write --topic rs.pp.cp.event-suggestion.reply

# Older Testing hosts predate Commerce's booking topics. Create missing topics only.
writes=(rs.cp.pp.{booking-{quote,create,status,cancel}.request,payment-settlement})
dead=(rs.pp.cp.{booking-{create,status,cancel}.reply,booking-outcome}.dlq)
reads=(rs.pp.cp.{booking-{quote,create,status,cancel}.reply,booking-outcome})
for topic in "${writes[@]}" "${reads[@]}" "${dead[@]}"; do
  kafka topics --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done
allow commerce Write "${writes[@]/#/--topic=}" "${dead[@]/#/--topic=}"
allow commerce Read "${reads[@]/#/--topic=}"
allow commerce Read --group cp-commerce
allow pp-fixture Read "${writes[@]/#/--topic=}"
allow pp-fixture Write "${reads[@]/#/--topic=}"

# A paid cancellation must survive a restart even after the requests expire.
closure=roomscanner.testing.pp.closures
kafka topics --create --if-not-exists --topic "$closure" --partitions 1 --replication-factor 1 \
  --config cleanup.policy=compact
allow pp-fixture Read --topic "$closure"
allow pp-fixture Write --topic "$closure"
