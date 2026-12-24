#!/usr/bin/env bash
# Breaks the registry of a disposable stack in two ways, repairs it, and checks that no service logged the password.
# Usage: ROOMSCANNER_DISPOSABLE_STACK=1 registry-log-check.sh COMPOSE_OPTION... (for example -f infra/compose.dev.yml)
set -euo pipefail

: "${REGISTRY_PASSWORD:?set the password of the disposable stack}"
expected=(api-gateway commerce-service discovery-service event-service identity-service notification-service review-service)
compose=(docker compose "$@")
config=$("${compose[@]}" config --format json)
project=$(node -p 'JSON.parse(require("node:fs").readFileSync(0, "utf8")).name' <<< "$config")
if [[ "${ROOMSCANNER_DISPOSABLE_STACK:-}" != 1 || "$project" != roomscanner-customer-dev ]]; then
  echo 'This check stops the registry. It only runs on the development stack, marked as disposable.' >&2
  exit 1
fi

configured=$(node -p '
  const { services } = JSON.parse(require("node:fs").readFileSync(0, "utf8"));
  Object.keys(services).filter(name => services[name].environment?.EUREKA_DEFAULT_ZONE).sort().join(" ");
' <<< "$config")
if [[ "$configured" != "${expected[*]}" ]]; then
  printf 'Services that use the registry: %s\nThis check expects: %s\n' "$configured" "${expected[*]}" >&2
  exit 1
fi

# Every container counts, so that a second replica cannot hide behind the first.
containers=() incomplete=()
for service in "${expected[@]}"; do
  replicas=1
  if [[ "$service" == commerce-service ]]; then replicas=2; fi
  listed=$("${compose[@]}" ps --quiet "$service")
  read -r -d '' -a ids <<< "$listed" || true
  if (( ${#ids[@]} != replicas )); then incomplete+=("$service (${#ids[@]} of $replicas)"); fi
  for id in "${ids[@]}"; do containers+=("$service $id"); done
done
if (( ${#incomplete[@]} )); then
  printf 'Wrong number of running containers: %s\n' "${incomplete[*]}" >&2
  exit 1
fi

# Every container must report the problem itself, or an empty log would pass.
await_line() {
  local expected_line=$1 since=$2 container attempt
  for container in "${containers[@]}"; do
    for ((attempt=0; attempt<60; attempt++)); do
      if docker logs --since "$since" "${container#* }" 2>&1 | grep -E -- "$expected_line" >/dev/null; then continue 2; fi
      sleep 2
    done
    printf '%s did not log: %s\n' "${container% *}" "$expected_line" >&2
    return 1
  done
}

start_registry() {
  REGISTRY_PASSWORD=$1 "${compose[@]}" up --detach --no-build --no-deps service-registry
}

now() { date -u +%Y-%m-%dT%H:%M:%SZ; }

trap 'start_registry "$REGISTRY_PASSWORD"' EXIT
since=$(now)
"${compose[@]}" stop --timeout 5 service-registry
await_line 'I/O error on (GET|PUT|POST) request' "$since"

since=$(now)
start_registry "not-$REGISTRY_PASSWORD"
await_line '(status code|statusCode=|status:?) ?401|401 UNAUTHORIZED|401 Unauthorized' "$since"

since=$(now)
start_registry "$REGISTRY_PASSWORD"
trap - EXIT
await_line 'registration status: 204' "$since"

leaking=()
for container in "${containers[@]}"; do
  # grep exits with 1 when no line matches. Any other failure means that the log was not checked.
  if ! lines=$(docker logs "${container#* }" 2>&1 | { grep -cF -- "$REGISTRY_PASSWORD" || [[ $? == 1 ]]; }); then
    printf 'Could not read the log of %s\n' "${container% *}" >&2
    exit 1
  fi
  if (( lines )); then leaking+=("${container% *}"); fi
done
if (( ${#leaking[@]} )); then
  printf 'The registry password is in the log of: %s\n' "${leaking[*]}" >&2
  exit 1
fi
printf 'No registry password in the logs of %s containers: %s\n' "${#containers[@]}" "${containers[*]% *}"
