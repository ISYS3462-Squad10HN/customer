#!/usr/bin/env bash
set -euo pipefail
umask 077
config=$(mktemp)
trap 'rm -f "$config"' EXIT

client_config() {
  local service=$1
  local name="${service^^}_PASSWORD"
  cat > "$config" <<EOF
security.protocol=SASL_SSL
ssl.truststore.type=PEM
ssl.truststore.location=/tls/ca.crt
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="$service" password="${!name}";
request.timeout.ms=5000
default.api.timeout.ms=8000
EOF
}

for service in identity discovery commerce event notification review; do
  client_config "$service"
  topic="roomscanner.cp.$service.local"
  # --list returns only the topics this principal may describe, so it checks the ACL directly.
  # (--describe also lists partition reassignments, which needs a cluster permission no service has.)
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --list | grep -Fx -- "$topic" >/dev/null
done

client_config commerce
visible=$(/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" --list)
for topic in rs.cp.pp.booking-create.request rs.cp.pp.payout-account.reply pms.booking.outcome; do
  grep -Fx -- "$topic" <<< "$visible" >/dev/null
done

client_config review
/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --list | grep -Fx -- roomscanner.cp.commerce.booking >/dev/null

client_config event
/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --list | grep -Fx -- roomscanner.cp.commerce.entitlement.reply >/dev/null

client_config notification
/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --list | grep -Fx -- roomscanner.cp.commerce.notice >/dev/null

client_config identity
topic=roomscanner.cp.identity.local
group="roomscanner.cp.identity.verify.$(date +%s)-$$"
message="roomscanner-smoke-$group"
printf '%s\n' "$message" | /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:9092 \
  --producer.config "$config" --producer-property delivery.timeout.ms=10000 \
  --producer-property request.timeout.ms=5000 --topic "$topic"
result=$(/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:9092 \
  --consumer.config "$config" --group "$group" --topic "$topic" --from-beginning \
  --timeout-ms 10000 --consumer-property enable.auto.commit=false)
grep -Fx -- "$message" <<< "$result" > /dev/null

visible=$(/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" --list)
if grep -Fx -- roomscanner.cp.review.local <<< "$visible" >/dev/null; then
  echo 'The identity principal can see the review topic' >&2
  exit 1
fi
if grep -E -- '^(rs|pms)\.' <<< "$visible" >/dev/null; then
  echo 'The identity principal can see partner topics' >&2
  exit 1
fi
