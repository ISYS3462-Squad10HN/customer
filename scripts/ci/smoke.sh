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
  "${compose[@]}" build "${missing[@]}"
fi

"${compose[@]}" up --detach --no-build --scale commerce-service="${ROOMSCANNER_COMMERCE_REPLICAS:-1}"
bash infra/smoke-stack.sh "$cert_dir/fullchain.pem"
bash infra/data/verify.sh
