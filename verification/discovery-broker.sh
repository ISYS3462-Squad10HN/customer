#!/usr/bin/env bash
# Only for the throwaway broker in verification/discovery-rehearsal.md.
set -euo pipefail
[[ ${DISCOVERY_REPLAY:-} == disposable ]] || exit 2
umask 077
config=$(mktemp)
trap 'rm -f "$config"' EXIT
cat >"$config" <<EOF
security.protocol=SASL_SSL
ssl.truststore.type=PEM
ssl.truststore.location=/tls/ca.crt
sasl.mechanism=PLAIN
sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required username="admin" password="$DATA_ADMIN_PASSWORD";
EOF
kafka() {
  local cmd="$1"
  shift
  "/opt/kafka/bin/kafka-$cmd.sh" --bootstrap-server kafka:9092 --command-config "$config" "$@"
}
request=rs.cp.pp.room-search.request
reply=rs.pp.cp.room-search.reply
for topic in "$request" "$reply"; do
  kafka topics --create --topic "$topic" --partitions 3 --replication-factor 1
done
kafka configs --alter --entity-type users --entity-name search-check \
  --add-config "SCRAM-SHA-512=[iterations=8192,password=${SEARCH_CHECK_PASSWORD:?}]" >/dev/null
grant() {
  kafka acls --add --allow-principal "User:$1" --operation "$2" --operation Describe --topic "$3"
}
grant discovery Write "$request"
grant discovery Read "$reply"
grant search-check Read "$request"
grant search-check Write "$reply"
kafka acls --add --allow-principal User:search-check --operation Read --operation Describe --group search-check
