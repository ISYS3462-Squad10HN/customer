#!/usr/bin/env bash
# Stage a fresh, isolated Testing CA and workload credentials. Never replace live files.
set -euo pipefail
umask 077
test "$(id -u)" = 0
test "$(hostname)" = roomscanner-testing
stage=/root/roomscanner-508/engagement-stage
test ! -e "$stage"
mkdir -m 0700 "$stage"
work=$(mktemp -d "$stage/.work.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
openssl req -x509 -newkey rsa:3072 -sha256 -days 45 -nodes \
  -keyout "$work/ca.key" -out "$stage/ca.crt" -subj "/CN=RoomScanner Testing Engagement CA" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  >/dev/null 2>&1
event_secret=$(openssl rand -hex 32)
inbox_secret=$(openssl rand -hex 32)
redis_secret=$(openssl rand -hex 32)
for service in event notification; do
  alias="$service-suggestion-private"
  password=$(openssl rand -hex 32)
  export KEY_PASSWORD="$password"
  openssl req -new -newkey rsa:3072 -nodes -sha256 -keyout "$work/$service.key" \
    -out "$work/$service.csr" -subj "/CN=$alias" >/dev/null 2>&1
  printf 'basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth,clientAuth\nsubjectAltName=DNS:%s,URI:urn:roomscanner:service:%s\n' \
    "$alias" "$service" > "$work/$service.ext"
  openssl x509 -req -sha256 -days 30 -in "$work/$service.csr" -CA "$stage/ca.crt" \
    -CAkey "$work/ca.key" -set_serial "0x$(openssl rand -hex 16)" \
    -extfile "$work/$service.ext" -out "$work/$service.crt" >/dev/null 2>&1
  openssl pkcs12 -export -inkey "$work/$service.key" -in "$work/$service.crt" \
    -certfile "$stage/ca.crt" -passout env:KEY_PASSWORD -out "$stage/$service.p12" \
    >/dev/null 2>&1
  if [ "$service" = event ]; then
    printf 'ENGAGEMENT_TLS_KEY_PASSWORD=%s\nGATEWAY_EVENT_SECRET=%s\n' "$password" "$event_secret" \
      > "$stage/event.env"
  else
    printf 'ENGAGEMENT_TLS_KEY_PASSWORD=%s\nGATEWAY_NOTIFICATION_SECRET=%s\nSPRING_DATA_REDIS_PASSWORD=%s\n' \
      "$password" "$inbox_secret" "$redis_secret" > "$stage/notification.env"
  fi
  unset KEY_PASSWORD password
done
printf 'GATEWAY_EVENT_SECRET=%s\nGATEWAY_NOTIFICATION_SECRET=%s\n' "$event_secret" "$inbox_secret" \
  > "$stage/gateway.env"
printf 'NOTIFICATION_REDIS_PASSWORD=%s\n' "$redis_secret" > "$stage/redis.env"
unset event_secret inbox_secret redis_secret
printf 'Testing engagement credentials staged privately.\n'
