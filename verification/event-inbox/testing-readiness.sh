#!/usr/bin/env bash
# Anonymous GETs only, against the documented Testing nginx listener.
set -eu
failed=0
check() {
  local path=$1 expected=$2 accept=$3 status
  if ! status=$(curl -q --noproxy '*' --silent --show-error --max-time 15 \
      --header "Accept: $accept" --output /dev/null --write-out '%{http_code}' \
      "http://127.0.0.1:3000$path"); then
    status=transport-error
  fi
  printf '%s expected=%s actual=%s\n' "$path" "$expected" "$status"
  if [[ "$status" != "$expected" ]]; then failed=1; fi
}

date -u '+%FT%TZ'
check /healthz 200 '*/*'
check /api/memberships/me 401 application/json
check /api/events 401 application/json
check /api/events/favorites 401 application/json
check /api/events/00000000-0000-0000-0000-000000000001 401 application/json
check /api/notifications 401 application/json
check /api/notifications/stream 401 text/event-stream
exit "$failed"
