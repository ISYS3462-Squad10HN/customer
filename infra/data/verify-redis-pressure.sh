#!/usr/bin/env bash
set -euo pipefail

# Deliberately restricted to the isolated hosted first-use stack. Never run against shared Redis.
[[ "${GITHUB_ACTIONS:-}" == true && "${COMPOSE_PROJECT_NAME:-}" == "rs-bootstrap-${GITHUB_RUN_ID:?}" ]]
compose=(docker compose -f infra/compose.dev.yml)

redis() {
  local service=$1
  shift
  "${compose[@]}" exec -T "$service" sh -ec 'export REDISCLI_AUTH="$REDIS_PASSWORD"; exec redis-cli --raw "$@"' sh "$@"
}

for service in identity discovery commerce event notification review; do
  name="redis-$service"
  [[ $(redis "$name" DBSIZE) == 0 ]]
  [[ $(redis "$name" CONFIG GET maxmemory | tail -1) == 100663296 ]]
  if [[ "$service" == identity ]]; then
    [[ $(redis "$name" CONFIG GET maxmemory-policy | tail -1) == noeviction ]]
    [[ $(redis "$name" CONFIG GET appendonly | tail -1) == yes ]]
    [[ $(redis "$name" CONFIG GET appendfsync | tail -1) == everysec ]]
  else
    [[ $(redis "$name" CONFIG GET maxmemory-policy | tail -1) == allkeys-lru ]]
    [[ $(redis "$name" CONFIG GET appendonly | tail -1) == no ]]
  fi
done

# Stream about 120 MiB to each of two disposable Redis instances, one role at a time.
writes() {
  local value key i
  printf -v value '%262144s' ''
  for ((i=0; i<480; i++)); do
    key="bootstrap:pressure:$i"
    printf '*3\r\n$3\r\nSET\r\n$%s\r\n%s\r\n$262144\r\n%s\r\n' "${#key}" "$key" "$value"
  done
}
evictions() {
  local value
  value=$(redis "$1" INFO stats | sed -n 's/^evicted_keys:\([0-9][0-9]*\)\r*$/\1/p')
  [[ "$value" =~ ^[0-9]+$ ]]
  echo "$value"
}

cache_result=$(writes | redis redis-discovery --pipe 2>&1)
grep -Eq 'errors: 0, replies: 480' <<< "$cache_result"
(( $(evictions redis-discovery) > 0 ))
[[ $(redis redis-discovery PING) == PONG ]]
echo 'Discovery Redis evicted cache entries and stayed available: PASS'

[[ $(redis redis-identity SET bootstrap:session retained) == OK ]]
if session_result=$(writes | redis redis-identity --pipe 2>&1); then
  echo 'Session Redis unexpectedly accepted all pressure writes.' >&2
  exit 1
fi
grep -q 'OOM' <<< "$session_result"
[[ $(evictions redis-identity) == 0 ]]
[[ $(redis redis-identity GET bootstrap:session) == retained ]]
echo 'Identity Redis rejected writes without evicting the existing session: PASS'
