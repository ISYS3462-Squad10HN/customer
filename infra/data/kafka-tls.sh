#!/bin/sh
# Create the squad CA and the Kafka broker certificate once (issue #46).
# Clients trust ca/ca.crt; only the broker mounts broker/broker.pem (PKCS#8 key + certificate chain).
set -eu
umask 077
dir=/tls
if [ -f "$dir/ca/ca.crt" ] && [ -f "$dir/broker/broker.pem" ]; then
  echo "Kafka TLS material already exists; keeping it."
  exit 0
fi
mkdir -p "$dir/ca" "$dir/broker"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 825 \
  -subj "/CN=RoomScanner Squad 10 Kafka CA" -keyout "$work/ca.key" -out "$work/ca.crt" 2>/dev/null
openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes \
  -subj "/CN=kafka" -keyout "$work/broker.key" -out "$work/broker.csr" 2>/dev/null
printf 'subjectAltName=%s\nextendedKeyUsage=serverAuth\n' "${KAFKA_TLS_SANS:-DNS:kafka,DNS:localhost}" > "$work/ext"
openssl x509 -req -in "$work/broker.csr" -CA "$work/ca.crt" -CAkey "$work/ca.key" -CAcreateserial \
  -days 825 -extfile "$work/ext" -out "$work/broker.crt" 2>/dev/null
openssl pkcs8 -topk8 -nocrypt -in "$work/broker.key" -out "$work/broker.pk8"
cat "$work/broker.pk8" "$work/broker.crt" "$work/ca.crt" > "$dir/broker/broker.pem"
cp "$work/ca.crt" "$dir/ca/ca.crt"
# The broker runs as uid 1000; clients only need the public CA certificate.
chown -R 1000:1000 "$dir/broker"
chmod 0500 "$dir/broker"
chmod 0400 "$dir/broker/broker.pem"
chmod 0755 "$dir/ca"
chmod 0444 "$dir/ca/ca.crt"
echo "Created Kafka TLS material for ${KAFKA_TLS_SANS:-DNS:kafka,DNS:localhost}."
