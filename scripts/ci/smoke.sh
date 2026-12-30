#!/usr/bin/env bash
set -euo pipefail

: "${ROOMSCANNER_IMAGE_TAG:?set the CI image tag}"
compose=(docker compose -f infra/compose.dev.yml -f infra/compose.ingress.yml -f infra/compose.e2e.yml)
cert_dir=infra/.ci-tls
export ROOMSCANNER_TLS_DIR=./.ci-tls
export ROOMSCANNER_SERVER_NAME=localhost
export ROOMSCANNER_HTTPS_BIND_IP=127.0.0.1
export ROOMSCANNER_HTTPS_PORT=3443
(umask 077; mkdir -p "$cert_dir"; openssl req -x509 -newkey rsa:2048 -sha256 -days 1 -nodes \
  -subj /CN=localhost -addext subjectAltName=DNS:localhost \
  -keyout "$cert_dir/privkey.pem" -out "$cert_dir/fullchain.pem" 2>/dev/null)
"${compose[@]}" config --quiet
docker compose -f infra/compose.dev.yml -f infra/compose.deploy.yml config --quiet
ROOMSCANNER_VM_PRIVATE_IP=10.77.0.14 ROOMSCANNER_EUREKA_URLS=http://10.77.0.14:8761/eureka/ \
  ROOMSCANNER_KAFKA_ADVERTISED_HOST=kafka.cp.internal \
  docker compose -f infra/compose.dev.yml -f infra/compose.deploy.yml -f infra/compose.vm.yml config --quiet
docker compose -f infra/compose.dev.yml -f infra/compose.watch.yml config --quiet
docker compose -f infra/compose.dev.yml -f infra/compose.performance.yml config --quiet

shopt -s nullglob
for image in ci-images/*.tar.gz; do
  sha256sum --check "${image%.tar.gz}.sha256"
  docker load --input "$image"
done

missing=()
components=$("${compose[@]}" config --format json | node -e '
  const config = JSON.parse(require("node:fs").readFileSync(0, "utf8"));
  for (const [name, service] of Object.entries(config.services)) {
    if (service.build) console.log(name + "\t" + service.image);
  }
')
while IFS=$'\t' read -r service image; do
  if ! docker image inspect "$image" >/dev/null 2>&1; then
    missing+=("$service")
  fi
done <<< "$components"

if (( ${#missing[@]} )); then
  if [[ "${ROOMSCANNER_REQUIRE_CI_IMAGES:-0}" == 1 ]]; then
    printf 'Verified image missing for %s\n' "${missing[@]}" >&2
    exit 1
  fi
  "${compose[@]}" build "${missing[@]}"
fi

"${compose[@]}" up --detach --no-build --scale commerce-service="${ROOMSCANNER_COMMERCE_REPLICAS:-1}"
if ! bash infra/smoke-stack.sh "$cert_dir/fullchain.pem"; then
  printf '\nCommerce registration and direct readiness in the disposable stack:\n' >&2
  registry=$(curl --fail --silent --max-time 5 --user "registry:$REGISTRY_PASSWORD" \
    --header 'Accept: application/json' http://127.0.0.1:8761/eureka/apps/COMMERCE-SERVICE) || registry=
  # Limit the diagnostic to actual Commerce containers on the known disposable app network.
  app_network=roomscanner-customer-dev_app
  for ((replica=1; replica<=${ROOMSCANNER_COMMERCE_REPLICAS:-1}; replica++)); do
    printf 'Replica %s:\n' "$replica" >&2
    container=$("${compose[@]}" ps -q commerce-service | sed -n "${replica}p")
    if [[ -n "$container" ]] && [[ -n "$registry" ]]; then
      replica_host=$(docker inspect --format '{{.Config.Hostname}}' "$container") || replica_host=
      app_ip=$(docker inspect --format '{{json .NetworkSettings.Networks}}' "$container" \
        | jq -r --arg app "$app_network" '.[$app].IPAddress // ""') || app_ip=
      if [[ -n "$replica_host" && "$app_ip" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]]; then
        jq -c --arg host "$replica_host" --arg ip "$app_ip" '
          [.application.instance[]? | select(.instanceId | contains($host))
            | {status, appIpMatches: (.ipAddr == $ip), port: .port["$"]}]
        ' <<< "$registry"
        if timeout 5 "${compose[@]}" exec -T api-gateway \
          bash -c 'exec 3<>"/dev/tcp/$1/8083"' bash "$app_ip" 2>/dev/null; then
          echo 'Gateway can reach the Commerce app-network port.'
        else
          echo 'Gateway cannot reach the Commerce app-network port.'
        fi
      fi
    fi
    if ! timeout 8 "${compose[@]}" exec -T --index "$replica" commerce-service bash -ec '
      exec 3<>/dev/tcp/127.0.0.1/8083
      printf "GET /actuator/health/readiness HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3
      sed "1,/^\r$/d" <&3
    ' | jq -ce '{status, components: ((.components // {}) | map_values(.status))}'; then
      echo 'No usable direct readiness response.' >&2
    fi
    for dependency in redis-commerce:6379 postgres:5432; do
      host=${dependency%:*}
      port=${dependency##*:}
      if timeout 5 "${compose[@]}" exec -T --index "$replica" commerce-service \
          bash -c 'exec 3<>"/dev/tcp/$1/$2"' bash "$host" "$port" 2>/dev/null; then
        printf '%s: TCP reachable\n' "$host"
      else
        printf '%s: TCP unreachable\n' "$host"
      fi
    done
  done
  # Diagnostics explain a failure without changing the smoke gate.
  exit 1
fi
bash infra/data/verify.sh
if [[ "${ROOMSCANNER_COMMERCE_REPLICAS:-1}" == 2 ]]; then
  # About three minutes, so only the full runs with two Commerce replicas include it.
  ROOMSCANNER_DISPOSABLE_STACK=1 bash infra/registry-log-check.sh "${compose[@]:2}"
fi
