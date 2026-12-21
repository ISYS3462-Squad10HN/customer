#!/usr/bin/env bash
# Cold first managed deployment for the VM4 Registry + Gateway pair only.
set +x
set -euo pipefail
umask 077
die() { printf '%s\n' "$*" >&2; exit 1; }
[[ $# == 4 ]] || die 'Usage: bootstrap-infra.sh REGISTRY_RECORD GATEWAY_RECORD APPROVED_SHA OWNED_APPROVAL'
root=${ROOMSCANNER_DEPLOY_ROOT:?set ROOMSCANNER_DEPLOY_ROOT}
source_root=${ROOMSCANNER_SOURCE_ROOT:-$root}
compose_root=${ROOMSCANNER_COMPOSE_ROOT:-$root}
[[ "$root" == /* && "$source_root" == /* && "$compose_root" == /* ]]
records=("$1" "$2")
sha=$3 approval=$4
[[ "$sha" =~ ^[a-f0-9]{40}$ ]]
seal() { [[ -f "$1" && ! -L "$1" && -O "$1" && $(stat -c %a -- "$1") == "$2" ]]; }
for f in "$root/.env.vm" "$root/vm-role" "$root/deployment-environment" "$approval"; do
  seal "$f" 600 || die 'Infra provisioning and approval must be operator-owned files of mode 0600.'
done
[[ $(<"$root/vm-role") == infra && $(<"$root/deployment-environment") == production ]] || die 'Only the marked Production Infra VM is in scope.'
state="$root/deployed"
mkdir -p -- "$state"
[[ -d "$state" && ! -L "$state" && -O "$state" && $(stat -c %a -- "$state") == 700 ]] || die 'Infra state directory is not securely provisioned.'
exec 8>"$state/infra-bootstrap.lock"
flock -w 90 8
for f in "$state/infra-first-pair.json" "$state/api-gateway.json" "$state/service-registry.json"; do
  [[ ! -e "$f" && ! -L "$f" ]] || die 'A managed Infra baseline is already recorded; bootstrap refused.'
done
git -C "$source_root" merge-base --is-ancestor "$sha" refs/remotes/origin/main || die 'Exact approved source is not on reviewed main.'
components=(service-registry api-gateway)
ports=(8761 8080)
digests=() versions=() tags=() images=() ids=() validated=() candidates=() old=()
for i in 0 1; do
  component=${components[i]}
  image="ghcr.io/isys3462-squad10hn/customer-$component"
  parsed=$(jq -cse --arg c "$component" --arg s "$sha" --arg im "$image" '
    if length==1 and (.[0] | type=="object" and keys==["commit","component","digest","image","version"] and
      .commit==$s and .component==$c and .image==$im and
      (.digest|type=="string" and test("^sha256:[a-f0-9]{64}$")) and
      (.version|type=="string" and test("^v(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")))
      then .[0] else error("invalid exact component release record") end
  ' -- "${records[i]}") || die 'Invalid exact component release record.'
  validated+=("$parsed")
  images+=("$image")
  digests+=("$(jq -r .digest <<< "$parsed")")
  versions+=("$(jq -r .version <<< "$parsed")")
  tags+=("$component/${versions[i]}")
done
expected=$(jq -cn --argjson r "${validated[0]}" --argjson g "${validated[1]}" '{serviceRegistry:$r,apiGateway:$g}')
now=$(date -u +%s)
plan=$(jq -cse --argjson expected "$expected" --argjson n "$now" '
  def sig: type=="string" and test("^[a-f0-9]{64}$");
  def metadata: type=="string" and test("^[A-Za-z0-9][A-Za-z0-9._/#:-]{1,119}$");
  def slot: type=="object" and keys==["composeHash","id"] and (.composeHash|sig) and
    (.id|type=="string" and (.=="none" or test("^[a-f0-9]{64}$")));
  if length==1 and (.[0]|type=="object" and
    keys==["expires","release","review","role","schema","scope","smokeSha256","targets"] and
    .schema==1 and .role=="infra" and .release==$expected and
    (.expires|type=="number" and floor==. and .>$n and .<=($n+86400)) and
    (.review|metadata) and (.scope|metadata) and (.smokeSha256|sig) and
    (.targets|type=="object" and keys==["api-gateway","service-registry"] and all(.[];slot)))
  then .[0] else error("invalid, expired or mismatched cold pair approval") end
' -- "$approval") || die 'Invalid, expired or mismatched cold pair approval.'
smoke_dir="$root/production-probes"
hook="$smoke_dir/infra-bootstrap-smoke"
check_hook() {
  [[ -d "$smoke_dir" && ! -L "$smoke_dir" && -O "$smoke_dir" && $(stat -c %a -- "$smoke_dir") == 700 ]] &&
    (seal "$hook" 500 || seal "$hook" 700) &&
    [[ $(sha256sum < "$hook" | cut -d' ' -f1) == "$(jq -r .smokeSha256 <<< "$plan")" ]]
}
check_hook || die 'Reviewed cold-pair smoke hook is missing or changed.'
unset DOCKER_HOST COMPOSE_ENV_FILES REGISTRY_PASSWORD
export DOCKER_CONTEXT=default
env_file="$root/.env.vm"
[[ $(grep -Ec '^[[:blank:]]*(export[[:blank:]]+)?REGISTRY_PASSWORD([[:blank:]]*[=:]|[[:blank:]]*$)' "$env_file") == 1 ]] &&
  grep -Eq '^REGISTRY_PASSWORD=[a-f0-9]{48}$' "$env_file" || die 'Invalid registry credential format.'
export REGISTRY_PASSWORD
REGISTRY_PASSWORD=$(sed -nE 's/^REGISTRY_PASSWORD=([a-f0-9]{48})$/\1/p' "$env_file")
compose=(docker compose --project-name roomscanner-customer-deploy --env-file "$env_file")
for overlay in compose.dev.yml compose.deploy.yml compose.vm.yml; do compose+=(-f "$compose_root/infra/$overlay"); done
check_targets() {
  local i c hash existing target observed
  old=()
  for i in 0 1; do
    c=${components[i]}
    target=$(jq -r --arg c "$c" '.targets[$c].id' <<< "$plan")
    hash=$(jq -r --arg c "$c" '.targets[$c].composeHash' <<< "$plan")
    [[ $("${compose[@]}" config --hash "$c") =~ ^$c[[:blank:]]+$hash$ ]] || die "Pinned Compose configuration differs for $c."
    existing=$("${compose[@]}" ps --all -q "$c")
    if [[ "$target" == none ]]; then [[ -z "$existing" ]] || die "Approved slot is not empty for $c."
    else
      [[ "$existing" == "$target" ]] || die "Approved container changed for $c."
      observed=$(docker inspect --type container --format '{{index .Config.Labels "com.docker.compose.config-hash"}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}}' "$target")
      [[ "$observed" == "$hash roomscanner-customer-deploy $c" ]] || die "Existing $c is not the approved Compose target."
    fi
    old+=("$existing")
  done
}
check_targets
probe=curlimages/curl:8.21.0@sha256:7c12af72ceb38b7432ab85e1a265cff6ae58e06f95539d539b654f2cfa64bb13
docker image inspect "$probe" >/dev/null 2>&1 || die 'Pinned readiness image is not staged on this Production target.'
timeout --kill-after=2s 15s docker run --rm --pull never --network none --security-opt no-new-privileges --cap-drop ALL "$probe" --version >/dev/null ||
  die 'Pinned readiness image cannot run offline on this Production target.'
for i in 0 1; do
  ref="${images[i]}@${digests[i]}"
  timeout --kill-after=5s 90s gh attestation verify "oci://$ref" --repo ISYS3462-Squad10HN/customer \
    --signer-workflow ISYS3462-Squad10HN/customer/.github/workflows/release.yml \
    --deny-self-hosted-runners --source-digest "$sha" --source-ref "refs/tags/${tags[i]}" >/dev/null ||
    die 'Exact hosted release attestation failed.'
  docker image inspect "$ref" >/dev/null 2>&1 || timeout --kill-after=5s 180s docker pull "$ref" >/dev/null
  [[ $(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$ref") == "$sha" ]] || die 'OCI source revision differs.'
  id=$(docker image inspect --format '{{.Id}}' "$ref")
  [[ "$id" =~ ^sha256:[a-f0-9]{64}$ ]]
  ids+=("$id")
done
check_targets
check_hook || die 'Cold-pair smoke hook changed during preflight.'
(( $(date -u +%s) < $(jq -r .expires <<< "$plan") )) || die 'Cold-pair approval expired before mutation.'
tmp=$(mktemp -d "$state/infra-bootstrap.XXXXXX")
override="$tmp/image.yml"
candidate_matches() {
  local i=$1 id=$2
  [[ "$id" =~ ^[a-f0-9]{12,64}$ && "$id" != "${old[i]}" ]] &&
    [[ $(docker container inspect --format '{{.Image}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}} {{index .Config.Labels "io.roomscanner.release.version"}}' "$id") == "${ids[i]} roomscanner-customer-deploy ${components[i]} ${versions[i]}" ]]
}
attempted=-1
cleanup() {
  local rc=$? i id
  if (( rc != 0 && attempted >= 0 )) && [[ ! -e "$state/infra-first-pair.json" ]]; then
    for (( i=attempted; i>=0; i-- )); do
      id=$("${compose[@]}" -f "$override" ps --all -q "${components[i]}") || continue
      if candidate_matches "$i" "$id"; then
        timeout --kill-after=2s 20s docker container stop "$id" >/dev/null ||
          printf 'Could not stop identified new %s; reconcile before retrying.\n' "${components[i]}" >&2
      fi
    done
    echo 'Cold pair failed. No managed baseline recorded; unmanaged images were not restored.' >&2
  fi
  rm -f -- "$tmp/image.yml" "$tmp/receipt.json"
  rmdir -- "$tmp"
  return "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
{
  echo services:
  for i in 0 1; do
    printf '  %s:\n    image: "%s@%s"\n    labels:\n      io.roomscanner.release.version: "%s"\n' \
      "${components[i]}" "${images[i]}" "${digests[i]}" "${versions[i]}"
  done
} > "$override"
for i in 0 1; do
  req=${components[i]}
  [[ $("${compose[@]}" ps --all -q "$req") == "${old[i]}" ]] || die "Infra slot changed before replacing $req."
  (( $(date -u +%s) < $(jq -r .expires <<< "$plan") )) || die 'Cold-pair approval expired during rollout.'
  attempted=$i
  timeout --kill-after=5s 75s "${compose[@]}" -f "$override" up --detach --no-deps --no-build --pull never --wait --wait-timeout 45 "$req"
  id=$("${compose[@]}" -f "$override" ps -q "$req")
  candidate_matches "$i" "$id" || die "Could not identify the exact running $req candidate."
  candidates+=("$id")
  body=$(timeout --kill-after=2s 25s docker run --rm --pull never --network "container:$id" \
    --security-opt no-new-privileges --cap-drop ALL "$probe" --fail --silent --show-error --max-time 4 \
    --retry 6 --retry-all-errors --retry-delay 1 "http://127.0.0.1:${ports[i]}/actuator/health/readiness")
  jq -e '.status=="UP"' >/dev/null <<< "$body"
done
check_hook || die 'Cold-pair smoke hook changed.'
scope=$(jq -r .scope <<< "$plan")
observed=$(env -i PATH=/usr/local/bin:/usr/bin:/bin HOME="${HOME:-/}" \
  timeout --kill-after=2s 45s "$hook" "$sha" "${candidates[0]}" "${digests[0]}" "${candidates[1]}" "${digests[1]}" "$scope" </dev/null | head -c 4097)
(( ${#observed} <= 4096 ))
jq -es --arg s "$scope" --arg r "${candidates[0]}" --arg g "${candidates[1]}" --arg rd "${digests[0]}" --arg gd "${digests[1]}" \
  '. == [{scope:$s,registry:$r,registryDigest:$rd,gateway:$g,gatewayDigest:$gd,status:"passed"}]' >/dev/null <<< "$observed" ||
  die 'Cold pair smoke did not prove both approved candidates.'
for i in 0 1; do
  id=$("${compose[@]}" -f "$override" ps -q "${components[i]}")
  [[ "$id" == "${candidates[i]}" ]] && candidate_matches "$i" "$id" || die 'Candidate changed during smoke.'
done
jq -n --argjson release "$expected" --argjson smoke "$observed" \
  '{schema:1,release:$release,smoke:$smoke}' > "$tmp/receipt.json"
mv -T -- "$tmp/receipt.json" "$state/infra-first-pair.json"
printf 'Recorded both healthy Infra components from %s.\n' "$sha"
