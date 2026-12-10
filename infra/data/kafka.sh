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
