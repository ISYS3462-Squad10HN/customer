#!/usr/bin/env bash
set -euo pipefail
compose=(docker compose -f infra/compose.dev.yml)

"${compose[@]}" exec -T postgres bash -s <<'SQL_CHECK'
set -euo pipefail
for service in identity discovery commerce event notification review; do
  variable="${service^^}_PASSWORD"
  export PGPASSWORD="${!variable}"
  result=$(psql -h 127.0.0.1 -XAt -U "$service" -d "$service" -c "SELECT current_user || ':' || current_database()")
  test "$result" = "$service:$service"
done
export PGPASSWORD="$IDENTITY_PASSWORD"
if psql -h 127.0.0.1 -XAt -U identity -d review -c 'SELECT 1' >/dev/null 2>&1; then
  echo 'The identity role unexpectedly connected to the review database' >&2
  exit 1
fi
SQL_CHECK

for service in identity discovery commerce event notification review; do
  "${compose[@]}" exec -T "redis-$service" sh -ec '
    REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw ping | grep -qx PONG
    redis-cli --raw ping | grep -q "^NOAUTH"
  '
done

"${compose[@]}" run --rm --no-deps -T --entrypoint bash kafka-init /bootstrap/verify-kafka.sh
