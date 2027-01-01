#!/usr/bin/env bash
# Testing only. Run in the isolated Kafka init container after review.
set -euo pipefail
umask 077
[[ "${ROOMSCANNER_TESTING_RATINGS_SETUP:-}" == "approved-testing" ]] || {
  echo 'Explicit Testing ratings setup is required' >&2
  exit 1
}
: "${DATA_ADMIN_PASSWORD:?Testing Kafka admin password is required}"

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

requests=(pms.rating.{partner-summaries,partner-reviews}.request)
responses=(pms.rating.{partner-summaries,partner-reviews}.response)
for topic in "${requests[@]}" "${responses[@]}"; do
  kafka topics --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=3600000
done
allow review Write "${requests[@]/#/--topic=}"
allow review Read "${responses[@]/#/--topic=}"
allow pms-fixture Read "${requests[@]/#/--topic=}"
allow pms-fixture Write "${responses[@]/#/--topic=}"
allow pms-fixture Read --group roomscanner.pms.fixture.ratings
