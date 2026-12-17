#!/usr/bin/env bash
set +x
set -euo pipefail
umask 077

: "${ROOMSCANNER_DEPLOY_ROOT:?set ROOMSCANNER_DEPLOY_ROOT to the configured Compose host directory}"
[[ "$ROOMSCANNER_DEPLOY_ROOT" == /* ]]
[[ $# == 3 || ( $# == 1 && "$1" == init-stores ) ]] ||
  { echo 'Usage: deploy.sh RELEASE_RECORD APPROVED_COMMIT APPROVED_TAG | init-stores' >&2; exit 1; }
root="$ROOMSCANNER_DEPLOY_ROOT"
env_file="$root/.env.vm"
for file in "$env_file" "$root/vm-role"; do
  if [[ ! -f "$file" || -L "$file" || ! -O "$file" || $(stat -c %a -- "$file") != 600 ]]; then
    echo 'The VM configuration files must be regular files owned by the deploy operator with mode 0600.' >&2
    exit 1
  fi
done
role=$(<"$root/vm-role")

compose=(docker compose --project-name roomscanner-customer-deploy --env-file "$env_file")
overlays=(compose.dev.yml compose.deploy.yml compose.vm.yml)
if [[ "$role" == web ]]; then overlays+=(compose.ingress.yml); fi
for overlay in "${overlays[@]}"; do
  [[ -f "$root/infra/$overlay" ]] || { echo 'A required VM Compose file is missing.' >&2; exit 1; }
  compose+=(-f "$root/infra/$overlay")
done
unset DOCKER_HOST COMPOSE_ENV_FILES
export DOCKER_CONTEXT=default
data_credentials=(DATA_ADMIN_PASSWORD IDENTITY_PASSWORD DISCOVERY_PASSWORD COMMERCE_PASSWORD EVENT_PASSWORD NOTIFICATION_PASSWORD REVIEW_PASSWORD)
unset REGISTRY_PASSWORD "${data_credentials[@]}"

require_credentials() {
  local credential assignment prior
  local -a assignments=()
  for credential in "$@"; do
    if [[ $(grep -Ec "^[[:blank:]]*(export[[:blank:]]+)?$credential([[:blank:]]*[=:]|[[:blank:]]*$)" "$env_file") != 1 ]] ||
      ! grep -Eq "^$credential=[a-f0-9]{48}$" "$env_file"; then
      printf 'Configure a unique 48-character hexadecimal value for %s in .env.vm.\n' "$credential" >&2
      return 1
    fi
    assignment=$(grep -E "^$credential=[a-f0-9]{48}$" "$env_file")
    for prior in "${assignments[@]}"; do
      if [[ "${prior#*=}" == "${assignment#*=}" ]]; then
        printf 'Configure different .env.vm values for %s and %s.\n' "${prior%%=*}" "$credential" >&2
        return 1
      fi
    done
    assignments+=("$assignment")
  done
  # Export only after all values pass; validated values take precedence over Compose dotenv.
  declare -gx "${assignments[@]}"
}

if [[ "$1" == init-stores ]]; then
  case "$role" in
    backend-a) stores=(postgres redis-identity redis-discovery redis-commerce redis-review) ;;
    backend-b) stores=(postgres redis-event redis-notification) ;;
    infra) stores=(kafka kafka-init) ;;
    *) echo 'This VM role has no Customer Portal stores.' >&2; exit 1 ;;
  esac
  require_credentials REGISTRY_PASSWORD "${data_credentials[@]}"
  "${compose[@]}" up --detach --no-build "${stores[@]}"
  if [[ "$role" == infra ]]; then "${compose[@]}" wait kafka-init; fi
  exit 0
fi

sha_pattern='^[0-9a-f]{40}$'
version_pattern='^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$'
digest_pattern='^sha256:[0-9a-f]{64}$'
release=$(jq -cers '
  if length == 1 and (.[0] | type == "object" and
    (keys == ["commit","component","digest","image","version"]) and all(.[]; type == "string" and test("^[a-z0-9./:_-]+$")))
  then .[0] else error("Invalid release record") end
' -- "$1")
COMPONENT=$(jq -r '.component' <<< "$release")
RELEASE_SHA=$(jq -r '.commit' <<< "$release")
VERSION=$(jq -r '.version' <<< "$release")
IMAGE_REPO=$(jq -r '.image' <<< "$release")
IMAGE_DIGEST=$(jq -r '.digest' <<< "$release")
[[ "$RELEASE_SHA" =~ $sha_pattern && "$RELEASE_SHA" == "$2" && "$IMAGE_DIGEST" =~ $digest_pattern && "$VERSION" =~ $version_pattern ]] ||
  { echo 'The release record must match the approved commit, version and digest format.' >&2; exit 1; }
[[ "$COMPONENT/$VERSION" == "$3" ]] ||
  { echo 'The release record does not match the approved component tag.' >&2; exit 1; }
[[ "$IMAGE_REPO" == "ghcr.io/isys3462-squad10hn/customer-$COMPONENT" ]] ||
  { echo 'The release image is outside the Customer Portal repository.' >&2; exit 1; }
case "$role:$COMPONENT" in
  backend-a:identity-service|backend-a:discovery-service|backend-a:commerce-service|backend-a:review-service|\
  backend-b:identity-service|backend-b:event-service|backend-b:notification-service|backend-b:review-service|\
  infra:api-gateway|infra:service-registry|web:web) ;;
  *) echo 'This component is outside the configured VM role.' >&2; exit 1 ;;
esac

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

state_dir="$root/deployed"
mkdir -p "$state_dir"
record="$state_dir/$COMPONENT.json"
exec 9>"$state_dir/$COMPONENT.lock"
flock -w 90 9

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
  if [[ "$VERSION" == "$previous_version" ]]; then
    [[ "$RELEASE_SHA" == "$base" && "$IMAGE_DIGEST" == "$previous_digest" ]] ||
      { echo 'This deployed version already identifies a different commit or digest.' >&2; exit 1; }
  elif [[ $(printf '%s\n' "$previous_version" "$VERSION" | LC_ALL=C sort -V | tail -n 1) != "$VERSION" ]]; then
    echo 'An older release cannot replace the active version.' >&2
    exit 1
  fi
fi
if ! git -C "$root" merge-base --is-ancestor "$RELEASE_SHA" refs/remotes/origin/main ||
  ! git -C "$root" merge-base --is-ancestor "${base:-$RELEASE_SHA}" "$RELEASE_SHA"; then
  echo 'The approved commit must be on reviewed main and descend from the deployed commit.' >&2
  exit 1
fi

owner_repo=ISYS3462-Squad10HN/customer
if ! gh attestation verify "oci://$IMAGE_REPO@$IMAGE_DIGEST" --repo "$owner_repo" \
  --signer-workflow "$owner_repo/.github/workflows/release.yml" --deny-self-hosted-runners \
  --source-digest "$RELEASE_SHA" --source-ref "refs/tags/$3" >/dev/null; then
  echo 'Could not verify release image provenance. The running service was left in place.' >&2
  exit 1
fi

required=(REGISTRY_PASSWORD)
case "$COMPONENT" in
  *-service)
    service=${COMPONENT%-service}
    required+=("${service^^}_PASSWORD")
    ;;
esac
require_credentials "${required[@]}"

temp_dir=$(mktemp -d "$state_dir/$COMPONENT.XXXXXX")
trap 'rm -rf -- "$temp_dir"' EXIT
override="$temp_dir/image.yml"
probe_image=curlimages/curl:8.21.0@sha256:7c12af72ceb38b7432ab85e1a265cff6ae58e06f95539d539b654f2cfa64bb13

apply_image() {
  local digest=$1 revision=$2 version=$3 id body
  printf 'services:\n  %s:\n    image: "%s@%s"\n    labels:\n      io.roomscanner.release.version: "%s"\n' \
    "$COMPONENT" "$IMAGE_REPO" "$digest" "$version" > "$override" || return 1
  # The digest is immutable. Keep the known-good local image usable during a registry outage.
  docker image inspect "$IMAGE_REPO@$digest" >/dev/null 2>&1 || docker pull "$IMAGE_REPO@$digest" || return 1
  [[ $(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' "$IMAGE_REPO@$digest") == "$revision" ]] || return 1
  "${compose[@]}" -f "$override" up --detach --no-deps --no-build --pull never --wait --wait-timeout 45 "$COMPONENT" || return 1
  id=$("${compose[@]}" -f "$override" ps -q "$COMPONENT") || return 1
  [[ "$id" =~ ^[0-9a-f]{12,64}$ ]] || return 1
  if [[ "$COMPONENT" == web ]]; then
    body=$(docker run --rm --pull never --network "container:$id" --security-opt no-new-privileges --cap-drop ALL "$probe_image" --fail --silent --show-error \
      --max-time 3 --retry 12 --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/healthz") || return 1
    [[ "$body" == ok ]]
  else
    body=$(docker run --rm --pull never --network "container:$id" --security-opt no-new-privileges --cap-drop ALL "$probe_image" --fail --silent --show-error \
      --max-time 3 --retry 12 --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/actuator/health/readiness") || return 1
    jq -e '.status == "UP"' <<< "$body" >/dev/null
  fi
}

docker image inspect "$probe_image" >/dev/null 2>&1 || docker pull "$probe_image"
if [[ -z "$base" ]]; then
  existing=$("${compose[@]}" ps -q "$COMPONENT")
  if [[ -n "$existing" ]]; then
    echo 'There is a running component without a local record. Reconcile it before replacing it.' >&2
    exit 1
  fi
elif ! docker image inspect "$IMAGE_REPO@$previous_digest" >/dev/null 2>&1; then
  # Stage the rollback image before changing the running component.
  docker pull "$IMAGE_REPO@$previous_digest"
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
