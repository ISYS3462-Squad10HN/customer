#!/usr/bin/env bash
# Temporary, for #388: change all seven services over and back, with the images that CI built.
set -euo pipefail
export ROOMSCANNER_TLS_DIR=./.ci-tls ROOMSCANNER_SERVER_NAME=localhost ROOMSCANNER_HTTPS_BIND_IP=127.0.0.1
export ROOMSCANNER_HTTPS_PORT=3443 ROOMSCANNER_COMMERCE_REPLICAS=2 ROOMSCANNER_DISPOSABLE_STACK=1
files=(-f infra/compose.dev.yml -f infra/compose.ingress.yml -f infra/compose.e2e.yml)
for tag in old new; do
  for archive in "images-$tag"/*.tar.gz; do
    (cd "images-$tag" && sha256sum --check --quiet <(sed 's# .*/#  #' "$(basename "$archive" .tar.gz).sha256"))
    image=$(docker load --quiet --input "$archive" | sed 's/^Loaded image: //')
    docker tag "$image" "${image%:*}:$tag"
    echo "IMAGE $tag ${image%:*} $(docker image inspect --format '{{.Id}}' "$image") revision $(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")"
  done
  (umask 077; mkdir -p "files-$tag/infra/.ci-tls"; openssl req -x509 -newkey rsa:2048 -sha256 -days 1 -nodes -subj /CN=localhost \
    -addext subjectAltName=DNS:localhost -keyout "files-$tag/infra/.ci-tls/privkey.pem" -out "files-$tag/infra/.ci-tls/fullchain.pem" 2>/dev/null)
  echo "FILES $tag commit $(git -C "files-$tag" rev-parse HEAD) compose.dev.yml $(sha256sum < "files-$tag/infra/compose.dev.yml" | cut -c1-64)"
done
step() { # label, image tag, files tag
  echo "::group::$1"
  (
    cd "files-$3"; export ROOMSCANNER_IMAGE_TAG=$2
    docker compose "${files[@]}" up --detach --no-build --scale commerce-service=2
    bash infra/smoke-stack.sh infra/.ci-tls/fullchain.pem
    bash infra/registry-log-check.sh "${files[@]}"
    bash infra/smoke-stack.sh infra/.ci-tls/fullchain.pem
    running=$(docker compose "${files[@]}" ps --format '{{.Image}}' | grep -c "^roomscanner/.*:$2$")
    echo "::endgroup::"
    echo "RESULT $1: $running containers on $2 images; seven services registered, 401 without password, HTTPS route up, outage and wrong password recovered, no password in the logs"
  )
}
step '1 old images, old files (today)' old old
step '2 new images, old files (image update only)' new old
step '3 new images, new files' new new
step '4 new images, old files (files back)' new old
step '5 old images, old files (images back)' old old
