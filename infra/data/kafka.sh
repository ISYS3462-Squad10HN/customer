#!/usr/bin/env bash
set -euo pipefail
umask 077

config=$(mktemp)
trap 'rm -f "$config"' EXIT
cat > "$config" <<EOF
security.protocol=SASL_SSL
ssl.truststore.type=PEM
ssl.truststore.location=/tls/ca.crt
sasl.mechanism=PLAIN
sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required username="admin" password="$DATA_ADMIN_PASSWORD";
request.timeout.ms=5000
default.api.timeout.ms=8000
EOF

ready=false
for ((attempt=0; attempt<24; attempt++)); do
  if /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" --list >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 2
done
if [[ "$ready" != true ]]; then
  echo 'Kafka did not accept authenticated administrative requests' >&2
  exit 1
fi

for service in identity discovery commerce event notification review; do
  password_variable="${service^^}_PASSWORD"
  /opt/kafka/bin/kafka-configs.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --alter --entity-type users --entity-name "$service" \
    --add-config "SCRAM-SHA-512=[iterations=8192,password=${!password_variable}]"
  prefix="roomscanner.cp.$service."
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --create --if-not-exists --topic "$prefix""local" --partitions 1 --replication-factor 1
  /opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --add --allow-principal "User:$service" --resource-pattern-type prefixed \
    --operation Read --operation Write --operation Describe --topic "$prefix"
  /opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --add --allow-principal "User:$service" --resource-pattern-type prefixed \
    --operation Read --operation Describe --group "$prefix"
done

# Commerce tells the Reviews Service the newest state of each booking. Compaction keeps one per booking.
# It waits a day, so a consumer that is being rebuilt still reads the newest state if an older one lands last.
topic=roomscanner.cp.commerce.booking
/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
  --config cleanup.policy=compact --config min.compaction.lag.ms=86400000
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:review --operation Read --operation Describe --topic "$topic"

# The Event Service asks Commerce for a customer's Premium period. Each side writes its own prefix.
question=roomscanner.cp.event.entitlement.request
answer=roomscanner.cp.commerce.entitlement.reply
for topic in "$question" "$answer"; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=3600000
done
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Read --operation Describe --topic "$question"
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:event --operation Read --operation Describe --topic "$answer"

# Customer notices from Commerce to the Notification Service. Each side writes only its own prefix.
for topic in roomscanner.cp.commerce.notice roomscanner.cp.notification.notice.dlq; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:notification --operation Read --operation Describe \
  --topic roomscanner.cp.commerce.notice

# Commerce's exchanges with the Provider Portal (API contract 2.0.0-draft.1). Each side provisions the
# topics it writes, plus the dead-letter topics for what it reads. The Provider Portal, or its Testing
# stand-in, provisions the reply and outcome topics.
writes=(rs.cp.pp.{booking-{quote,create,status,cancel}.request,payment-settlement}
  rs.pp.cp.{booking-{create,status,cancel}.reply,booking-outcome}.dlq)
reads=(rs.pp.cp.{booking-{quote,create,status,cancel}.reply,booking-outcome})
for topic in "${writes[@]}"; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Write --operation Describe "${writes[@]/#/--topic=}"
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Read --operation Describe "${reads[@]/#/--topic=}"
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Read --operation Describe --group cp-commerce

# Payout account setup (API contract PR 52). A request carries an email and a reply can carry a
# single-use link, so both live for ten minutes and neither has a dead-letter topic. The Provider
# Portal provisions the request topic with the same limits.
/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --create --if-not-exists --topic rs.cp.pp.payout-account.reply --partitions 3 \
  --replication-factor 1 --config retention.ms=600000 --config segment.ms=600000
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Write --operation Describe \
  --topic rs.cp.pp.payout-account.reply
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Read --operation Describe \
  --topic rs.pp.cp.payout-account.request

# Commerce's exchanges with the PMS (PMS contract parts 2 and 4). The reader provisions a topic, so
# Commerce owns the answers and outcomes. The PMS, or its Testing stand-in, provisions the requests.
answers=(pms.booking.{{quote,create,cancel}.response,outcome})
for topic in "${answers[@]}" "${answers[@]/%/.dlq}"; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --command-config "$config" \
    --create --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
done
writes=(pms.booking.{quote,create,cancel}.request "${answers[@]/%/.dlq}")
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Write --operation Describe \
  "${writes[@]/#/--topic=}"
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Read --operation Describe \
  "${answers[@]/#/--topic=}"
/opt/kafka/bin/kafka-acls.sh --bootstrap-server kafka:9092 --command-config "$config" \
  --add --allow-principal User:commerce --operation Read --operation Describe --group cp-commerce-pms
