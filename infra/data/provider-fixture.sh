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
[[ -z "${FIXTURE_PMS_KAFKA_PASSWORD:-}" || "$FIXTURE_PMS_KAFKA_PASSWORD" =~ ^[A-Za-z0-9_-]{16,}$ ]] || {
  echo 'Use at least 16 letters, digits, - or _ for the PMS fixture password' >&2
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
request.timeout.ms=5000
default.api.timeout.ms=8000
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

# Bookings. Commerce creates the topics it writes. The Provider Portal side creates its replies.
# The stand-in reads the requests again after a restart, so both sides keep them for seven days.
booking_requests=(--topic rs.cp.pp.payment-settlement)
booking_replies=(--topic rs.pp.cp.booking-outcome)
for operation in booking-quote booking-create booking-status booking-cancel; do
  booking_requests+=(--topic "rs.cp.pp.$operation.request")
  booking_replies+=(--topic "rs.pp.cp.$operation.reply")
done
for topic in "${booking_replies[@]}"; do
  [[ "$topic" == --topic ]] && continue
  kafka topics --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done
allow pp-fixture Read "${booking_requests[@]}"
allow pp-fixture Write "${booking_replies[@]}"

# The PMS stand-in is optional: set its password to create its topics and login too.
[[ -n "${FIXTURE_PMS_KAFKA_PASSWORD:-}" ]] || exit 0
kafka configs --alter --entity-type users --entity-name pms-fixture \
  --add-config "SCRAM-SHA-512=[iterations=8192,password=$FIXTURE_PMS_KAFKA_PASSWORD]" >/dev/null
requests=()
replies=()
for operation in cities providers rooms; do
  requests+=(--topic "pms.search.$operation.request")
  replies+=(--topic "pms.search.$operation.response")
  for topic in "pms.search.$operation.request" "pms.search.$operation.response"; do
    kafka topics --create --if-not-exists --topic "$topic" --partitions 1 --replication-factor 1 \
      --config retention.ms=3600000
  done
done
allow discovery Write "${requests[@]}"
allow discovery Read "${replies[@]}"
allow pms-fixture Read "${requests[@]}"
allow pms-fixture Write "${replies[@]}"
allow pms-fixture Read --group roomscanner.pms.fixture

# Partner bookings. Commerce creates the topics it reads (data/kafka.sh). The PMS side creates the
# requests and keeps them for seven days, because the stand-in reads them again after a restart.
booking_requests=()
booking_answers=(--topic pms.booking.outcome)
for operation in quote create cancel; do
  booking_requests+=(--topic "pms.booking.$operation.request")
  booking_answers+=(--topic "pms.booking.$operation.response")
  kafka topics --create --if-not-exists --topic "pms.booking.$operation.request" --partitions 3 \
    --replication-factor 1 --config retention.ms=604800000
done
allow pms-fixture Read "${booking_requests[@]}"
allow pms-fixture Write "${booking_answers[@]}"
