#!/usr/bin/env bash
set -euo pipefail
umask 077

: "${ROOMSCANNER_DEPLOY_ROOT:?set ROOMSCANNER_DEPLOY_ROOT to the configured Compose host directory}"
[[ "$ROOMSCANNER_DEPLOY_ROOT" == /* ]]
case "$COMPONENT" in
  identity-service) port=8081 ;;
  discovery-service) port=8082 ;;
  commerce-service) port=8083 ;;
  event-service) port=8084 ;;
  notification-service) port=8086 ;;
  review-service) port=8085 ;;
  api-gateway) port=8080 ;;
  service-registry) port=8761 ;;
  web) port=8080 ;;
  *) echo 'Invalid release component.' >&2; exit 1 ;;
esac

root="$ROOMSCANNER_DEPLOY_ROOT"
state_dir="$root/deployed"
if [[ ! -f "$root/.env.deploy" || ! -f "$root/infra/compose.deploy.yml" || ! -f "$root/infra/compose.dev.yml" || ! -f "$root/infra/compose.ingress.yml" ]]; then
  echo 'The target requires .env.deploy and the base, deployment and ingress Compose files. See scripts/release/CONTEXT.md.' >&2
  exit 1
fi
mkdir -p "$state_dir"
record="$state_dir/$COMPONENT.json"
exec 9>"$state_dir/$COMPONENT.lock"
flock -w 90 9

sha_pattern='^[0-9a-f]{40}$'
version_pattern='^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
digest_pattern='^sha256:[0-9a-f]{64}$'
base=
previous_digest=
previous_version=
if [[ -e "$record" ]]; then
  base=$(jq -er '.commit' "$record")
  previous_digest=$(jq -er '.digest' "$record")
  previous_version=$(jq -er '.version' "$record")
  [[ "$base" =~ $sha_pattern && "$previous_digest" =~ $digest_pattern && "$previous_version" =~ $version_pattern ]]
  jq -e --arg component "$COMPONENT" --arg image "$IMAGE_REPO" \
    '.component == $component and .image == $image' "$record" >/dev/null
fi

if [[ "${1:-}" == inventory ]]; then
  printf 'base=%s\nprevious_version=%s\n' "$base" "$previous_version" >> "$GITHUB_OUTPUT"
  exit 0
fi
[[ "${1:-}" == deploy && "$base" == "$EXPECTED_BASE" ]] || { echo 'The deployment baseline changed. Re-run the release.' >&2; exit 1; }
[[ "$RELEASE_SHA" =~ $sha_pattern && "$IMAGE_DIGEST" =~ $digest_pattern && "$VERSION" =~ $version_pattern ]]
[[ "$IMAGE_REPO" =~ ^ghcr\.io/[a-z0-9._-]+/[a-z0-9._-]+$ ]]
for credential in REGISTRY_PASSWORD DATA_ADMIN_PASSWORD IDENTITY_PASSWORD DISCOVERY_PASSWORD COMMERCE_PASSWORD EVENT_PASSWORD NOTIFICATION_PASSWORD REVIEW_PASSWORD; do
  unset "$credential"
  if [[ $(grep -c "^$credential=" "$root/.env.deploy") != 1 ]] || ! grep -Eq "^$credential=[a-f0-9]{48}$" "$root/.env.deploy"; then
    printf 'Configure a unique 48-character hexadecimal value for %s in .env.deploy.\n' "$credential" >&2
    exit 1
  fi
done

temp_dir=$(mktemp -d "$state_dir/$COMPONENT.XXXXXX")
trap 'rm -rf -- "$temp_dir"' EXIT
override="$temp_dir/image.yml"
compose=(docker compose --project-name roomscanner-customer-deploy --env-file "$root/.env.deploy" -f "$root/infra/compose.dev.yml" -f "$root/infra/compose.deploy.yml" -f "$root/infra/compose.ingress.yml")
probe_image=curlimages/curl:8.21.0

apply_image() {
  local digest=$1 revision=$2 version=$3 id body
  printf 'services:\n  %s:\n    image: "%s@%s"\n    labels:\n      io.roomscanner.release.version: "%s"\n' \
    "$COMPONENT" "$IMAGE_REPO" "$digest" "$version" > "$override" || return 1
  docker pull "$IMAGE_REPO@$digest" || return 1
  [[ $(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' "$IMAGE_REPO@$digest") == "$revision" ]] || return 1
  "${compose[@]}" -f "$override" up --detach --no-deps --no-build --pull never --wait --wait-timeout 45 "$COMPONENT" || return 1
  id=$("${compose[@]}" -f "$override" ps -q "$COMPONENT") || return 1
  [[ "$id" =~ ^[0-9a-f]{12,64}$ ]] || return 1
  if [[ "$COMPONENT" == web ]]; then
    body=$(docker run --rm --network "container:$id" "$probe_image" --fail --silent --show-error \
      --max-time 3 --retry 12 --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/healthz") || return 1
    [[ "$body" == ok ]]
  else
    body=$(docker run --rm --network "container:$id" "$probe_image" --fail --silent --show-error \
      --max-time 3 --retry 12 --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/actuator/health/readiness") || return 1
    jq -e '.status == "UP"' <<< "$body" >/dev/null
  fi
}

docker image inspect "$probe_image" >/dev/null 2>&1 || docker pull "$probe_image"
if [[ -z "$base" ]]; then
  existing=$("${compose[@]}" ps -q "$COMPONENT")
  if [[ -n "$existing" && -z $(docker inspect --format '{{ index .Config.Labels "io.roomscanner.release.version" }}' "$existing") ]]; then
    echo 'An unmanaged component is running. Reconcile the deployment record before replacing it.' >&2
    exit 1
  fi
fi
jq -n --arg component "$COMPONENT" --arg version "$VERSION" --arg commit "$RELEASE_SHA" \
  --arg image "$IMAGE_REPO" --arg digest "$IMAGE_DIGEST" \
  '{component: $component, version: $version, commit: $commit, image: $image, digest: $digest}' > "$temp_dir/next.json"

if apply_image "$IMAGE_DIGEST" "$RELEASE_SHA" "$VERSION" && mv -f -- "$temp_dir/next.json" "$record"; then
  printf 'Deployed %s %s at %s.\n' "$COMPONENT" "$VERSION" "$IMAGE_DIGEST"
  exit 0
fi

echo 'Deployment failed. Restoring the last successful target state.' >&2
if [[ -n "$base" ]]; then
  apply_image "$previous_digest" "$base" "$previous_version" || { echo 'Automatic rollback failed.' >&2; exit 1; }
else
  "${compose[@]}" stop "$COMPONENT"
fi
exit 1
