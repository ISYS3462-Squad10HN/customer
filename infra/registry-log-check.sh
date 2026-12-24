#!/usr/bin/env bash
# Breaks the registry of a disposable stack in two ways, repairs it, and checks that no service logged the password.
# Usage: registry-log-check.sh COMPOSE_OPTION... (for example -f infra/compose.dev.yml)
set -euo pipefail

: "${REGISTRY_PASSWORD:?set the password of the disposable stack}"
compose=(docker compose "$@")
clients=$("${compose[@]}" config --format json | node -e '
  const { services } = JSON.parse(require("node:fs").readFileSync(0, "utf8"));
  console.log(Object.keys(services).filter(name => services[name].environment?.EUREKA_DEFAULT_ZONE).join("\n"));
')
running=$("${compose[@]}" ps --services --status running)
mapfile -t clients < <(grep -Fx -- "$clients" <<< "$running")
(( ${#clients[@]} )) || { echo 'No running service uses the registry.' >&2; exit 1; }

log() { "${compose[@]}" logs --no-color --no-log-prefix "$@" 2>&1; }

# Every service must report the problem itself, or an empty log would pass.
await_line() {
  local expected=$1 since=$2 client found
  for client in "${clients[@]}"; do
    found=
    for ((attempt=0; attempt<60; attempt++)); do
      if log --since "$since" "$client" | grep -E -- "$expected" >/dev/null; then found=1; break; fi
      sleep 2
    done
    [[ -n "$found" ]] || { printf '%s did not log: %s\n' "$client" "$expected" >&2; return 1; }
  done
}

start_registry() {
  REGISTRY_PASSWORD=$1 "${compose[@]}" up --detach --no-build --no-deps service-registry
}

now() { date -u +%Y-%m-%dT%H:%M:%SZ; }

since=$(now)
"${compose[@]}" stop --timeout 5 service-registry
await_line 'I/O error on (GET|PUT|POST) request' "$since"

since=$(now)
start_registry "not-$REGISTRY_PASSWORD"
await_line '(status code|statusCode=|status:?) ?401|401 UNAUTHORIZED|401 Unauthorized' "$since"

since=$(now)
start_registry "$REGISTRY_PASSWORD"
await_line 'registration status: 204' "$since"

leaking=()
for client in "${clients[@]}"; do
  if log "$client" | grep -F -- "$REGISTRY_PASSWORD" >/dev/null; then leaking+=("$client"); fi
done
if (( ${#leaking[@]} )); then
  printf 'The registry password is in the log of: %s\n' "${leaking[*]}" >&2
  exit 1
fi
printf 'No registry password in the logs of: %s\n' "${clients[*]}"
