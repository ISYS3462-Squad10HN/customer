#!/usr/bin/env bash
set -euo pipefail

: "${REGISTRY_PASSWORD:?set a local registry password}"

await() {
  local url=$1 expected=$2
  shift 2
  for ((attempt=0; attempt<90; attempt++)); do
    if curl --fail --silent --max-time 4 "$@" "$url" | grep -F -- "$expected" >/dev/null; then
      return 0
    fi
    sleep 2
  done
  printf 'Expected response not observed for %s\n' "$url" >&2
  return 1
}

await http://127.0.0.1:8080/actuator/health/readiness '"status":"UP"'
if [[ $# -gt 0 ]]; then
  ingress=https://localhost:3443
  tls=(--cacert "$1" --resolve localhost:3443:127.0.0.1)
  await "$ingress/healthz" ok "${tls[@]}"
  await "$ingress/" '<title>RoomScanner | Customer Portal</title>' "${tls[@]}"
  await "$ingress/api/v1/_e2e/readiness" '"status":"UP"' "${tls[@]}"
else
  await http://127.0.0.1:3000/healthz ok
  await http://127.0.0.1:3000/ '<title>RoomScanner | Customer Portal</title>'
fi

for service in IDENTITY-SERVICE DISCOVERY-SERVICE COMMERCE-SERVICE EVENT-SERVICE NOTIFICATION-SERVICE REVIEW-SERVICE API-GATEWAY; do
  await "http://127.0.0.1:8761/eureka/apps/$service" '<status>UP</status>' --user "registry:$REGISTRY_PASSWORD" --header "Accept: application/xml"
done

status=$(curl --silent --output /dev/null --write-out '%{http_code}' http://127.0.0.1:8761/eureka/apps)
test "$status" = 401

if [[ "${ROOMSCANNER_COMMERCE_REPLICAS:-1}" == 2 ]]; then
  [[ $# -gt 0 ]]
  registry=http://127.0.0.1:8761/eureka/apps/COMMERCE-SERVICE
  await_commerce_instances() {
    local expected=$1 count
    for ((attempt=0; attempt<45; attempt++)); do
      count=$(curl --fail --silent --max-time 4 --user "registry:$REGISTRY_PASSWORD" \
        --header "Accept: application/json" "$registry" | jq -r '
          [.application.instance[]? | select(.status == "UP")] as $up
          | if (($up | map(.instanceId) | unique | length) == ($up | length)) and
               (($up | map(.ipAddr) | unique | length) == ($up | length))
            then ($up | length) else -1 end
        ' 2>/dev/null) || count=
      if [[ "$count" == "$expected" ]]; then return 0; fi
      sleep 2
    done
    printf 'Expected %s healthy distinct Commerce instance(s) in Eureka\n' "$expected" >&2
    return 1
  }

  await_commerce_instances 2
  compose=(docker compose -f infra/compose.dev.yml -f infra/compose.ingress.yml -f infra/compose.e2e.yml)
  container_ids=$("${compose[@]}" ps -q commerce-service)
  mapfile -t replicas <<< "$container_ids"
  [[ "${#replicas[@]}" == 2 && -n "${replicas[0]}" && -n "${replicas[1]}" ]]
  replica="${replicas[0]}"
  trap 'docker start "$replica" >/dev/null' EXIT
  docker stop --time 15 "$replica" >/dev/null
  await_commerce_instances 1
  await "$ingress/api/v1/_e2e/readiness" '"status":"UP"' "${tls[@]}"
  echo "HTTPS gateway route stayed available with one Commerce replica stopped."
fi
