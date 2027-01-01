#!/usr/bin/env bash
set +x
set -euo pipefail
umask 077
# Top-level call sites are pinned to this exact native executable for both checks.
# The no-write branch parses the same role+record+component and runs the SAME credential predicate.
prerequisites_only=0
if [[ ${1-} == --check-prerequisites ]]; then
  shift; [[ $# == 3 && $1 != init-stores && $1 != --* ]] || exit 71
  prerequisites_only=1
fi

: "${ROOMSCANNER_DEPLOY_ROOT:?set ROOMSCANNER_DEPLOY_ROOT to the configured Compose host directory}"
[[ "$ROOMSCANNER_DEPLOY_ROOT" == /* ]]
[[ $# == 3 || ( $# == 5 && "$4" == --bootstrap ) || ( $# == 1 && "$1" == init-stores ) ]] ||
  { echo 'Usage: deploy.sh RELEASE_RECORD APPROVED_COMMIT APPROVED_TAG [--bootstrap CONTAINER_ID|none] | init-stores' >&2; exit 1; }
root="$ROOMSCANNER_DEPLOY_ROOT"
source_root=${ROOMSCANNER_SOURCE_ROOT:-"$root"}
compose_root=${ROOMSCANNER_COMPOSE_ROOT:-"$root"}
[[ "$source_root" == /* && "$compose_root" == /* ]]
bootstrap_container=${5-}
if (( $# == 5 )); then
  [[ "$bootstrap_container" == none || "$bootstrap_container" =~ ^[0-9a-f]{64}$ ]] ||
    { echo 'Bootstrap requires the exact existing container ID, or none for an empty slot.' >&2; exit 1; }
fi
env_file="$root/.env.vm"
for file in "$env_file" "$root/vm-role"; do
  if [[ ! -f "$file" || -L "$file" || ! -O "$file" || $(stat -c %a -- "$file") != 600 ]]; then
    echo 'The VM configuration files must be regular files owned by the deploy operator with mode 0600.' >&2
    exit 1
  fi
done
role=$(<"$root/vm-role")

# Production sandbox is selected explicitly in the protected VM environment.
# Reject duplicate or malformed settings before Compose can interpret them.
sandbox_setting() {
  local name=$1 pattern=$2
  [[ $(grep -Ec "^[[:blank:]]*(export[[:blank:]]+)?$name([[:blank:]]*[=:]|[[:blank:]]*$)" "$env_file" || true) == 1 ]] &&
    grep -Eq "^$name=($pattern)$" "$env_file" ||
    { printf 'Invalid Production sandbox setting: %s.\n' "$name" >&2; return 1; }
}
sandbox_helper() {
  local file=$1 directory mode
  shift
  [[ -f "$file" && $(realpath -e -- "$file") == "$file" ]] || return 1
  case $(stat -c '%u:%a:%h' -- "$file") in 0:644:1|0:444:1) ;; *) return 1 ;; esac
  directory=${file%/*}
  while [[ "$directory" != / ]]; do
    [[ $(stat -c %u -- "$directory") == 0 ]] || return 1
    mode=$(stat -c %a -- "$directory")
    (( (8#$mode & 8#022) == 0 )) || return 1
    directory=${directory%/*}
    [[ -n "$directory" ]] || directory=/
  done
  python3 -IB "$file" "$@"
}
sandbox_enabled=0
if grep -Eq '^[[:blank:]]*(export[[:blank:]]+)?ROOMSCANNER_STRIPE_SANDBOX_ENABLED([[:blank:]]*[=:]|[[:blank:]]*$)' "$env_file"; then
  sandbox_setting ROOMSCANNER_STRIPE_SANDBOX_ENABLED 'true|false'
  if grep -qx 'ROOMSCANNER_STRIPE_SANDBOX_ENABLED=true' "$env_file"; then sandbox_enabled=1; fi
fi
# Normal Production Google transport is independent of the SSO switch, so a
# separately reviewed path can be staged with SSO still off. Only the protected
# file selects it; a temporary Stripe sandbox must never carry this path.
google_setting() {
  local name=$1 pattern=$2
  [[ $(grep -Ec "^[[:blank:]]*(export[[:blank:]]+)?$name([[:blank:]]*[=:]|[[:blank:]]*$)" "$env_file" || true) == 1 ]] &&
    grep -Eq "^$name=($pattern)$" "$env_file" ||
    { printf 'Invalid Production Google setting: %s.\n' "$name" >&2; return 1; }
}
google_enabled=0
if grep -Eq '^[[:blank:]]*(export[[:blank:]]+)?ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED([[:blank:]]*[=:]|[[:blank:]]*$)' "$env_file"; then
  google_setting ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED 'true|false'
  if grep -qx 'ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true' "$env_file"; then google_enabled=1; fi
fi
if (( google_enabled )); then
  [[ "$role" == backend-a || "$role" == backend-b ]] && (( ! sandbox_enabled )) ||
    { echo 'Production Google egress requires a normal Identity backend.' >&2; exit 1; }
  google_setting ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET '[0-9.]+/29'
  google_setting ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP '[0-9.]+'
  google_setting ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP '[0-9.]+'
fi
if [[ "$role" == backend-a || "$role" == backend-b ]] && (( ! sandbox_enabled )) &&
   grep -Eq '^[[:blank:]]*(export[[:blank:]]+)?ROOMSCANNER_IDENTITY_SSO_ENABLED([[:blank:]]*[=:]|[[:blank:]]*$)' "$env_file"; then
  google_setting ROOMSCANNER_IDENTITY_SSO_ENABLED 'true|false'
  if grep -qx 'ROOMSCANNER_IDENTITY_SSO_ENABLED=true' "$env_file"; then
    (( google_enabled )) || { echo 'Google sign-in requires the reviewed Production Google egress path.' >&2; exit 1; }
    google_setting ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED 'true'
  fi
fi
# Compose must take both the transport selection and bridge settings from the
# protected file, not an inherited shell. The Identity settings are scrubbed below.
unset "${!ROOMSCANNER_PRODUCTION_GOOGLE_@}"

# The optional Premium origin must come only from the protected file, including
# absence or a blank value. Reject dotenv expansion/quoting; Commerce remains
# authoritative for validating the canonical HTTPS origin.
if grep -Eq '^[[:blank:]]*(export[[:blank:]]+)?COMMERCE_PREMIUM_CHECKOUT_ORIGIN([[:blank:]]*[=:]|[[:blank:]]*$)' "$env_file"; then
  sandbox_setting COMMERCE_PREMIUM_CHECKOUT_ORIGIN "(https://[^[:space:]#\$'\"\\\\]+)?"
fi
unset COMMERCE_PREMIUM_CHECKOUT_ORIGIN
compose=(docker compose --project-name roomscanner-customer-deploy --env-file "$env_file")
overlays=(compose.dev.yml compose.deploy.yml compose.vm.yml)
if [[ "$role" == web ]]; then overlays+=(compose.ingress.yml); fi
if (( google_enabled )); then overlays+=(compose.production-google-oauth.yml); fi
if (( sandbox_enabled )) && [[ "$role" == backend-a || "$role" == backend-b || "$role" == infra ]]; then
  overlays+=(compose.production-sandbox.yml)
  # Compose must use the protected file for sandbox settings.
  unset STRIPE_SECRET_KEY STRIPE_PUBLISHABLE_KEY COMMERCE_WEBHOOK_SECRET GATEWAY_COMMERCE_SECRET \
    GATEWAY_REDIS_PASSWORD ROOMSCANNER_IDENTITY_ACCESS_KEY ROOMSCANNER_IDENTITY_SEALING_KEY \
    ROOMSCANNER_SANDBOX_REGISTRATION_KEY ROOMSCANNER_SANDBOX_EMAILS \
    ROOMSCANNER_SANDBOX_DIRECTORY_JDBC_URL ROOMSCANNER_SANDBOX_SHARD_A_JDBC_URL \
    ROOMSCANNER_SANDBOX_SHARD_B_JDBC_URL ROOMSCANNER_SANDBOX_IDENTITY_DB_PASSWORD \
    ROOMSCANNER_SANDBOX_COMMERCE_JDBC_URL ROOMSCANNER_SANDBOX_COMMERCE_DB_PASSWORD \
    ROOMSCANNER_IDENTITY_REDIS_HOST ROOMSCANNER_SANDBOX_MAIL_ENABLED COMMERCE_CHECKOUT_ENABLED
fi
for overlay in "${overlays[@]}"; do
  [[ -f "$compose_root/infra/$overlay" ]] || { echo 'A required VM Compose file is missing.' >&2; exit 1; }
  compose+=(-f "$compose_root/infra/$overlay")
done
unset DOCKER_HOST COMPOSE_ENV_FILES
export DOCKER_CONTEXT=default
data_credentials=(DATA_ADMIN_PASSWORD IDENTITY_PASSWORD DISCOVERY_PASSWORD COMMERCE_PASSWORD EVENT_PASSWORD NOTIFICATION_PASSWORD REVIEW_PASSWORD)
unset REGISTRY_PASSWORD "${data_credentials[@]}"
# Compose prefers the shell over .env.vm. Identity's switches and its Google client must come from the protected file.
unset "${!ROOMSCANNER_IDENTITY_@}"

# Rendering does not start containers. The independently reviewed, root-owned
# validator must accept this exact optional configuration before any native apply.
# Keep rendered settings and error detail out of the deployment log.
validate_google_config() {
  (( google_enabled )) || return 0
  local subnet workload adapter
  subnet=$(sed -n 's/^ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET=//p' "$env_file")
  workload=$(sed -n 's/^ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP=//p' "$env_file")
  adapter=$(sed -n 's/^ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP=//p' "$env_file")
  if ! "${compose[@]}" config --format json 2>/dev/null | sandbox_helper \
      "$source_root/scripts/release/production_google_oauth_config.py" "$subnet" "$workload" "$adapter"; then
    echo 'Production Google OAuth configuration did not pass its reviewed guard.' >&2
    return 1
  fi
}

require_credentials() {
  local credential assignment prior
  local -a assignments=()
  local -A requested=()
  for credential in "$@"; do
    case "$credential" in
      REGISTRY_PASSWORD|DATA_ADMIN_PASSWORD|IDENTITY_PASSWORD|DISCOVERY_PASSWORD|COMMERCE_PASSWORD|EVENT_PASSWORD|NOTIFICATION_PASSWORD|REVIEW_PASSWORD) ;;
      *) return 1 ;;
    esac
    [[ -z ${requested[$credential]+x} ]] || return 1
    requested[$credential]=1
    if [[ $(grep -Ec "^[[:blank:]]*(export[[:blank:]]+)?$credential([[:blank:]]*[=:]|[[:blank:]]*$)" "$env_file") != 1 ]] ||
      ! grep -Eq "^$credential=([a-f0-9]{48}|[a-f0-9]{64})$" "$env_file"; then
      printf 'Invalid or duplicate required native configuration entry: %s.\n' "$credential" >&2
      return 1
    fi
    assignment=$(grep -E "^$credential=([a-f0-9]{48}|[a-f0-9]{64})$" "$env_file")
    for prior in "${assignments[@]}"; do
      if [[ "${prior#*=}" == "${assignment#*=}" ]]; then
        printf 'Configure different .env.vm values for %s and %s.\n' "${prior%%=*}" "$credential" >&2
        return 1
      fi
    done
    assignments+=("$assignment")
  done
  # The read-only precheck never exports credentials, even on success.
  if (( prerequisites_only )); then return 0; fi
  declare -gx "${assignments[@]}"
}

if [[ "$1" == init-stores ]]; then
  if (( sandbox_enabled )) && [[ "$role" == backend-a ]]; then
    sandbox_setting GATEWAY_REDIS_PASSWORD '[a-f0-9]{48}|[a-f0-9]{64}'
  fi
  case "$role" in
    backend-a) stores=(postgres redis-identity redis-discovery redis-commerce redis-review) ;;
    backend-b) stores=(postgres redis-event redis-notification) ;;
    infra) stores=(kafka kafka-init) ;;
    *) echo 'This VM role has no Customer Portal stores.' >&2; exit 1 ;;
  esac
  require_credentials REGISTRY_PASSWORD "${data_credentials[@]}"
  validate_google_config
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

native_required_credentials() {
  local service
  local -a required=(REGISTRY_PASSWORD)
  if [[ "$COMPONENT" == *-service ]]; then
    service=${COMPONENT%-service}
    required+=("${service^^}_PASSWORD")
  fi
  require_credentials "${required[@]}"
  validate_google_config
  if (( sandbox_enabled )); then
    case "$COMPONENT" in
      identity-service)
        sandbox_setting ROOMSCANNER_IDENTITY_ACCESS_KEY '[A-Za-z0-9+/]{43}='
        sandbox_setting ROOMSCANNER_IDENTITY_SEALING_KEY '[A-Za-z0-9+/]{43}='
        sandbox_setting ROOMSCANNER_SANDBOX_REGISTRATION_KEY '[a-f0-9]{64}'
        sandbox_setting ROOMSCANNER_SANDBOX_EMAILS '(roomscanner-508-[a-f0-9]{32}@example[.]invalid,){3}roomscanner-508-[a-f0-9]{32}@example[.]invalid'
        [[ $(sed -n 's/^ROOMSCANNER_SANDBOX_EMAILS=//p' "$env_file" | tr ',' '\n' | sort -u | wc -l) -eq 4 ]] ||
          { echo 'Invalid Production sandbox account list.' >&2; return 1; }
        sandbox_setting ROOMSCANNER_SANDBOX_IDENTITY_DB_PASSWORD '[a-f0-9]{64}'
        sandbox_setting ROOMSCANNER_SANDBOX_DIRECTORY_JDBC_URL 'jdbc:postgresql://[0-9.]+:5432/identity_sandbox'
        sandbox_setting ROOMSCANNER_SANDBOX_SHARD_A_JDBC_URL 'jdbc:postgresql://[0-9.]+:5432/identity_sandbox_a'
        sandbox_setting ROOMSCANNER_SANDBOX_SHARD_B_JDBC_URL 'jdbc:postgresql://[0-9.]+:5432/identity_sandbox_b'
        sandbox_setting ROOMSCANNER_SANDBOX_MAIL_ENABLED 'true|false'
        if grep -qx 'ROOMSCANNER_SANDBOX_MAIL_ENABLED=true' "$env_file"; then
          sandbox_helper /usr/local/libexec/rs508-prod-mail-ready.py --preflight < <(
            sed -n 's/^ROOMSCANNER_SANDBOX_EMAILS=//p' "$env_file")
        else
          sandbox_helper /usr/local/libexec/rs508-prod-mail-ready.py --store
        fi
        if [[ "$role" == backend-a ]]; then
          sandbox_setting GATEWAY_REDIS_PASSWORD '[a-f0-9]{48}|[a-f0-9]{64}'
        fi
        ;;
      commerce-service)
        sandbox_setting STRIPE_SECRET_KEY 'sk_test_[A-Za-z0-9_]+'
        sandbox_setting STRIPE_PUBLISHABLE_KEY 'pk_test_[A-Za-z0-9_]+'
        sandbox_setting COMMERCE_WEBHOOK_SECRET 'whsec_[A-Za-z0-9_]+'
        sandbox_setting GATEWAY_COMMERCE_SECRET '[a-f0-9]{48}|[a-f0-9]{64}'
        sandbox_setting COMMERCE_CHECKOUT_ENABLED 'true|false'
        sandbox_setting ROOMSCANNER_SANDBOX_COMMERCE_DB_PASSWORD '[a-f0-9]{64}'
        sandbox_setting ROOMSCANNER_SANDBOX_COMMERCE_JDBC_URL 'jdbc:postgresql://[0-9.]+:5432/commerce_sandbox'
        ;;
      api-gateway)
        sandbox_setting GATEWAY_COMMERCE_SECRET '[a-f0-9]{48}|[a-f0-9]{64}'
        sandbox_setting GATEWAY_REDIS_PASSWORD '[a-f0-9]{48}|[a-f0-9]{64}'
        sandbox_setting ROOMSCANNER_IDENTITY_ACCESS_KEY '[A-Za-z0-9+/]{43}='
        sandbox_setting ROOMSCANNER_IDENTITY_REDIS_HOST '[0-9.]+'
        ;;
    esac
  fi
}
if (( prerequisites_only )); then
  native_required_credentials
  printf 'native prerequisites passed\n'
  exit 0
fi

state_dir="$root/deployed"
mkdir -p "$state_dir"
record="$state_dir/$COMPONENT.json"
if [[ "$role" == infra ]]; then
  exec 8>"$state_dir/infra-bootstrap.lock"
  flock -s -w 90 8
fi
exec 9>"$state_dir/$COMPONENT.lock"
flock -w 90 9

base=
previous_digest=
previous_version=
previous_record=
pair="$state_dir/infra-first-pair.json"
if [[ -e "$record" || -L "$record" ]]; then
  previous_record=$(jq -ce . "$record")
elif [[ "$role" == infra && ( -e "$pair" || -L "$pair" ) ]]; then
  [[ -f "$pair" && ! -L "$pair" && -O "$pair" && $(stat -c %a -- "$pair") == 600 ]]
  case "$COMPONENT" in service-registry) pair_key=serviceRegistry ;; api-gateway) pair_key=apiGateway ;; *) exit 1 ;; esac
  previous_record=$(jq -ce --arg k "$pair_key" 'select(.schema==1) | .release[$k] | objects' "$pair")
fi
if [[ -n "$previous_record" ]]; then
  [[ -z "$bootstrap_container" ]] || { echo 'An official release is already recorded; bootstrap refused.' >&2; exit 1; }
  base=$(jq -er '.commit' <<< "$previous_record")
  previous_digest=$(jq -er '.digest' <<< "$previous_record")
  previous_version=$(jq -er '.version' <<< "$previous_record")
  [[ "$base" =~ $sha_pattern && "$previous_digest" =~ $digest_pattern && "$previous_version" =~ $version_pattern ]]
  jq -e --arg component "$COMPONENT" --arg image "$IMAGE_REPO" \
    '.component == $component and .image == $image' >/dev/null <<< "$previous_record"
  if [[ "$VERSION" == "$previous_version" ]]; then
    [[ "$RELEASE_SHA" == "$base" && "$IMAGE_DIGEST" == "$previous_digest" ]] ||
      { echo 'This deployed version already identifies a different commit or digest.' >&2; exit 1; }
  elif [[ $(printf '%s\n' "$previous_version" "$VERSION" | LC_ALL=C sort -V | tail -n 1) != "$VERSION" ]]; then
    echo 'An older release cannot replace the active version.' >&2
    exit 1
  fi
fi
if ! git -C "$source_root" merge-base --is-ancestor "$RELEASE_SHA" refs/remotes/origin/main ||
  ! git -C "$source_root" merge-base --is-ancestor "${base:-$RELEASE_SHA}" "$RELEASE_SHA"; then
  echo 'The approved commit must be on reviewed main and descend from the deployed commit.' >&2
  exit 1
fi


production_smoke_sha=
production_smoke_scope=
production_smoke_hook="$root/production-probes/release-smoke"

production_smoke_check_hook() {
  local directory="$root/production-probes" observed mode
  if [[ ! -d "$directory" || -L "$directory" || ! -O "$directory" || $(stat -c %a -- "$directory") != 700 ||
        ! -f "$production_smoke_hook" || -L "$production_smoke_hook" || ! -O "$production_smoke_hook" || ! -x "$production_smoke_hook" ]]; then
    echo 'Production cross-service smoke hook is not securely provisioned.' >&2
    return 1
  fi
  mode=$(stat -c %a -- "$production_smoke_hook") || return 1
  [[ "$mode" == 500 || "$mode" == 700 ]] || return 1
  observed=$(sha256sum < "$production_smoke_hook") || return 1
  [[ "${observed%% *}" == "$production_smoke_sha" ]] ||
    { echo 'Production cross-service smoke hook differs from its approved revision.' >&2; return 1; }
}

production_preflight() {
  local approval="$root/production-release.json" marker="$root/deployment-environment"
  local plan dependency expected observed hook mode now actual rollback_identity wanted key
  rollback_identity=$previous_digest
  local -a dependencies=()
  if [[ ! -e "$marker" && ! -L "$marker" && ! -e "$approval" && ! -L "$approval" &&
        ${ROOMSCANNER_REQUIRE_PRODUCTION_APPROVAL:-0} == 0 && -z "$bootstrap_container" ]]; then
    return 0
  fi
  for file in "$marker" "$approval"; do
    if [[ ! -f "$file" || -L "$file" || ! -O "$file" || $(stat -c %a -- "$file") != 600 ]]; then
      echo 'Production marker and approval must be operator-owned regular files with mode 0600.' >&2
      return 1
    fi
  done
  [[ $(<"$marker") == production ]] || { echo 'Invalid Production deployment marker.' >&2; return 1; }
  now=$(date -u +%s)
  if ! plan=$(jq -ces --arg tag "$1" --arg sha "$RELEASE_SHA" --arg digest "$IMAGE_DIGEST" \
      --arg rollback "$rollback_identity" --arg role "$role" --arg target "$bootstrap_container" --argjson now "$now" '
    def evidence: type == "string" and test("^[A-Za-z0-9][A-Za-z0-9._/#:-]{1,119}$");
    def digest: type == "string" and test("^sha256:[0-9a-f]{64}$");
    if length == 1 and (.[0] | type == "object" and
      keys == (if $target == "" then ["commit","compatibility","digest","expires","forwardEvidence","probes","review","role","rollbackDigest","rollbackEvidence","smoke","tag"]
                else ["bootstrapPlan","bootstrapTarget","commit","compatibility","digest","expires","forwardEvidence","probes","review","role","smoke","tag"] end) and
      .tag == $tag and .commit == $sha and .digest == $digest and .role == $role and
      (.review | evidence) and (.forwardEvidence | evidence) and
      (.smoke | type == "object" and keys == ["scope","sha256"] and (.scope | evidence) and
        (.sha256 | type == "string" and test("^[0-9a-f]{64}$"))) and
      (if $target == "" then (.rollbackEvidence | evidence) and (.rollbackDigest | digest) and .rollbackDigest == $rollback and
        (.compatibility == "rolling-compatible" or .compatibility == "coordinated")
       else (.bootstrapPlan | evidence) and .bootstrapTarget == $target and .compatibility == "bootstrap"
       end) and
      (.expires | type == "number" and floor == . and . > $now and . <= ($now + 86400)) and
      (.probes | type == "object" and all(.[]; type == "object" and
        keys == ["digest","kind","sha256","version"] and
        (.digest | digest) and (.kind == "registry-manifest" or .kind == "local-image") and
        (.sha256 | type == "string" and test("^[0-9a-f]{64}$")) and
        (.version | type == "string" and test("^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$")))))
    then .[0] else error("Production approval is malformed, expired or not for this exact release and role") end
  ' -- "$approval" 2>/dev/null); then
    echo 'Production approval is malformed, expired or not for this exact release and role.' >&2
    return 1
  fi
  if [[ $(jq -r '.compatibility' <<< "$plan") == coordinated ]]; then
    echo 'Coordinated or incompatible releases require a separate reviewed ordered rollout plan; single-component apply refused.' >&2
    return 1
  fi
  production_smoke_sha=$(jq -er '.smoke.sha256' <<< "$plan") || return 1
  production_smoke_scope=$(jq -er '.smoke.scope' <<< "$plan") || return 1
  production_smoke_check_hook || return 1
  case "$COMPONENT" in
    web) dependencies=(gateway) ;;
    api-gateway) dependencies=(registry) ;;
    service-registry) dependencies=(gateway) ;; # Gateway is a required live compatibility consumer.
    *-service) dependencies=(registry postgres redis kafka) ;;
  esac
  wanted=$(jq -c -n '$ARGS.positional | sort' --args "${dependencies[@]}")
  if ! jq -e --argjson wanted "$wanted" '(.probes | keys) as $have |
      all($wanted[]; . as $required | $have | index($required) != null)' >/dev/null <<< "$plan"; then
    echo 'Production approval is missing a required dependency probe.' >&2
    return 1
  fi
  # Additional directly involved peers named by the reviewed compatibility matrix also gate apply.
  while IFS= read -r key; do
    case "$key" in
      gateway|registry|postgres|redis|kafka|identity-service|discovery-service|commerce-service|event-service|notification-service|review-service|web|pms) ;;
      *) echo 'Production approval names an unrecognized compatibility peer.' >&2; return 1 ;;
    esac
    if [[ " ${dependencies[*]} " != *" $key "* ]]; then dependencies+=("$key"); fi
  done < <(jq -r '.probes | keys[]' <<< "$plan")
  if (( ${#dependencies[@]} )); then
    local probes="$root/production-probes"
    if [[ ! -d "$probes" || -L "$probes" || ! -O "$probes" || $(stat -c %a -- "$probes") != 700 ]]; then
      echo 'Production dependency probes must be provisioned in an operator-owned mode-0700 directory.' >&2
      return 1
    fi
  fi
  for dependency in "${dependencies[@]}"; do
    hook="$probes/$dependency"
    expected=$(jq -er --arg dependency "$dependency" '.probes[$dependency].sha256' <<< "$plan")
    if [[ ! -f "$hook" || -L "$hook" || ! -O "$hook" || ! -x "$hook" ]]; then
      printf 'Production dependency probe is not provisioned: %s.\n' "$dependency" >&2
      return 1
    fi
    mode=$(stat -c %a -- "$hook")
    [[ "$mode" == 500 || "$mode" == 700 ]] || return 1
    observed=$(sha256sum < "$hook")
    [[ "${observed%% *}" == "$expected" ]] ||
      { printf 'Production dependency probe differs from approved revision: %s.\n' "$dependency" >&2; return 1; }
  done
  for dependency in "${dependencies[@]}"; do
    # Only approved read-only host probes, with bounded runtime and no secret-rich output.
    if ! actual=$(env -u GH_TOKEN -u GITHUB_TOKEN -u GH_ENTERPRISE_TOKEN -u GITHUB_ENTERPRISE_TOKEN timeout --kill-after=2s 15s "$probes/$dependency" "$COMPONENT" 2>/dev/null </dev/null | head -c 4097); then
      printf 'Required Production dependency not proven healthy: %s.\n' "$dependency" >&2
      return 1
    fi
    if (( ${#actual} > 4096 )) || ! jq -es --argjson approval "$plan" --arg dependency "$dependency" '
      $approval.probes[$dependency] as $expected |
      length == 1 and (.[0] | type == "object" and keys == ["digest","kind","status","version"] and
        .status == "healthy" and .version == $expected.version and
        .kind == $expected.kind and .digest == $expected.digest)
    ' >/dev/null 2>&1 <<< "$actual"; then
      printf 'Required Production dependency health, image or version differs from approval: %s.\n' "$dependency" >&2
      return 1
    fi
  done
}

if ! timeout --kill-after=5s 90s bash "$(dirname -- "${BASH_SOURCE[0]}")/verify-image.sh" \
  "$IMAGE_REPO" "$IMAGE_DIGEST" "$RELEASE_SHA" "$3" >/dev/null; then
  echo 'Could not verify release image provenance. The running service was left in place.' >&2
  exit 1
fi

native_required_credentials
if (( sandbox_enabled )) && [[ "$COMPONENT" == commerce-service ]]; then
  sandbox_helper /usr/local/libexec/rs508-prod-stripe-ready.py
fi
production_preflight "$3"

temp_dir=$(mktemp -d "$state_dir/$COMPONENT.XXXXXX")
trap 'rm -rf -- "$temp_dir"' EXIT
override="$temp_dir/image.yml"
probe_image=curlimages/curl:8.21.0@sha256:7c12af72ceb38b7432ab85e1a265cff6ae58e06f95539d539b654f2cfa64bb13

production_smoke_candidate() {
  local digest=$1 id=$2 candidate active expected
  candidate=$("${compose[@]}" -f "$override" ps -q "$COMPONENT") || return 1
  [[ "$candidate" == "$id" ]] || return 1
  expected=$(docker image inspect --format '{{.Id}}' "$IMAGE_REPO@$digest") || return 1
  [[ "$expected" =~ $digest_pattern ]] || return 1
  active=$(docker container inspect --format '{{.Image}} {{.State.Running}}' "$id") || return 1
  [[ "$active" == "$expected true" ]]
}

production_smoke() {
  local phase=$1 digest=$2 revision=$3 version=$4 id=$5 actual
  [[ -n "$production_smoke_sha" ]] || return 0
  production_smoke_check_hook || return 1
  production_smoke_candidate "$digest" "$id" ||
    { echo 'Production candidate is not running the expected image before cross-service smoke.' >&2; return 1; }
  # The reviewed guest-local executable must test the deployed candidate through the
  # intended private integration route, and must not write user or production data.
  if ! actual=$(env -i PATH=/usr/local/bin:/usr/bin:/bin HOME="${HOME:-/}" \
      timeout --kill-after=2s 45s "$production_smoke_hook" "$phase" "$COMPONENT" "$id" \
      "$digest" "$revision" "$version" "$production_smoke_scope" 2>/dev/null </dev/null | head -c 4097); then
    printf 'Production cross-service smoke failed (%s).\n' "$phase" >&2
    return 1
  fi
  if (( ${#actual} > 4096 )) || ! jq -es --arg component "$COMPONENT" --arg phase "$phase" \
      --arg digest "$digest" --arg id "$id" --arg scope "$production_smoke_scope" '
    length == 1 and (.[0] | type == "object" and
      keys == ["component","container","digest","phase","scope","status"] and
      .status == "passed" and .component == $component and .container == $id and
      .digest == $digest and .phase == $phase and .scope == $scope)
  ' >/dev/null 2>&1 <<< "$actual"; then
    printf 'Production cross-service smoke did not attest the expected target and scope (%s).\n' "$phase" >&2
    return 1
  fi
  production_smoke_candidate "$digest" "$id" ||
    { echo 'Production candidate changed during cross-service smoke.' >&2; return 1; }
}

check_readiness() {
  local id=$1 retries=$2 body
  if [[ "$COMPONENT" == web ]]; then
    body=$(docker run --rm --pull never --network "container:$id" --security-opt no-new-privileges --cap-drop ALL "$probe_image" --fail --silent --show-error \
      --max-time 3 --retry "$retries" --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/healthz") || return 1
    [[ "$body" == ok ]] || return 1
  else
    body=$(docker run --rm --pull never --network "container:$id" --security-opt no-new-privileges --cap-drop ALL "$probe_image" --fail --silent --show-error \
      --max-time 3 --retry "$retries" --retry-all-errors --retry-delay 2 "http://127.0.0.1:$port/actuator/health/readiness") || return 1
    jq -e '.status == "UP"' <<< "$body" >/dev/null || return 1
  fi
}

stage_image() {
  local digest=$1 revision=$2
  # Keep a known-good local image usable during a registry outage.
  docker image inspect "$IMAGE_REPO@$digest" >/dev/null 2>&1 || docker pull "$IMAGE_REPO@$digest" || return 1
  [[ $(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' "$IMAGE_REPO@$digest") == "$revision" ]]
}

baseline_matches() {
  local id=$1 expected active
  [[ $("${compose[@]}" ps -q "$COMPONENT") == "$id" ]] || return 1
  expected=$(docker image inspect --format '{{.Id}}' "$IMAGE_REPO@$previous_digest") || return 1
  [[ "$expected" =~ $digest_pattern ]] || return 1
  active=$(docker container inspect --format '{{.Image}} {{.State.Running}}' "$id") || return 1
  [[ "$active" == "$expected true" ]]
}

production_baseline() {
  local id=$1
  [[ "$id" =~ ^[0-9a-f]{12,64}$ ]] ||
    { echo 'Pre-existing Production baseline is not running.' >&2; return 1; }
  baseline_matches "$id" &&
    [[ $(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' "$IMAGE_REPO@$previous_digest") == "$base" ]] ||
    { echo 'Pre-existing Production baseline image or revision drifted.' >&2; return 1; }
  check_readiness "$id" 0 ||
    { echo 'Pre-existing Production baseline is not ready.' >&2; return 1; }
  baseline_matches "$id" ||
    { echo 'Pre-existing Production baseline changed during readiness check.' >&2; return 1; }
}

apply_image() {
  local digest=$1 revision=$2 version=$3 phase=$4 id
  printf 'services:\n  %s:\n    image: "%s@%s"\n    labels:\n      io.roomscanner.release.version: "%s"\n' \
    "$COMPONENT" "$IMAGE_REPO" "$digest" "$version" > "$override" || return 1
  if [[ "${5:-}" != staged ]]; then stage_image "$digest" "$revision" || return 1; fi
  "${compose[@]}" -f "$override" up --detach --no-deps --no-build --pull never --wait --wait-timeout 45 "$COMPONENT" || return 1
  id=$("${compose[@]}" -f "$override" ps -q "$COMPONENT") || return 1
  [[ "$id" =~ ^[0-9a-f]{12,64}$ ]] || return 1
  check_readiness "$id" 12 || return 1
  production_smoke "$phase" "$digest" "$revision" "$version" "$id"
}

if [[ -n "$production_smoke_sha" ]]; then
  # Production targets must not reach the public registry just to run readiness.
  docker image inspect "$probe_image" >/dev/null 2>&1 ||
    { echo 'Pinned readiness image is not staged on this Production target.' >&2; exit 1; }
  timeout --kill-after=2s 15s docker run --rm --pull never --network none --security-opt no-new-privileges --cap-drop ALL "$probe_image" --version >/dev/null ||
    { echo 'Pinned readiness image cannot run offline on this Production target.' >&2; exit 1; }
else
  docker image inspect "$probe_image" >/dev/null 2>&1 || docker pull "$probe_image"
fi
if [[ -z "$base" ]]; then
  existing=$("${compose[@]}" ps --all -q "$COMPONENT")
  if [[ "$bootstrap_container" == none ]]; then
    [[ -z "$existing" ]] || { echo 'Approved bootstrap slot is not empty.' >&2; exit 1; }
  elif [[ -n "$bootstrap_container" ]]; then
    [[ "$existing" == "$bootstrap_container" ]] || { echo 'Approved bootstrap container changed.' >&2; exit 1; }
    config=$("${compose[@]}" config --hash "$COMPONENT")
    [[ "$config" =~ ^$COMPONENT[[:blank:]]+([a-f0-9]{64})$ ]] || exit 1
    config_hash=${BASH_REMATCH[1]}
    [[ $(docker container inspect --format '{{index .Config.Labels "com.docker.compose.config-hash"}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}}' "$bootstrap_container") == "$config_hash roomscanner-customer-deploy $COMPONENT" ]] ||
      { echo 'Existing bootstrap container does not match the pinned Compose configuration.' >&2; exit 1; }
  elif [[ -n "$existing" ]]; then
    echo 'There is a running component without a local record. Reconcile it before replacing it.' >&2
    exit 1
  fi
elif [[ -z "$production_smoke_sha" ]] && ! docker image inspect "$IMAGE_REPO@$previous_digest" >/dev/null 2>&1; then
  # Stage the rollback image before changing the running component.
  docker pull "$IMAGE_REPO@$previous_digest"
fi
jq -n --arg component "$COMPONENT" --arg version "$VERSION" --arg commit "$RELEASE_SHA" \
  --arg image "$IMAGE_REPO" --arg digest "$IMAGE_DIGEST" \
  '{component: $component, version: $version, commit: $commit, image: $image, digest: $digest}' > "$temp_dir/next.json"

if [[ -n "$bootstrap_container" ]]; then
  docker image inspect "$IMAGE_REPO@$IMAGE_DIGEST" >/dev/null 2>&1 || docker pull "$IMAGE_REPO@$IMAGE_DIGEST"
  new_image_id=$(docker image inspect --format '{{.Id}}' "$IMAGE_REPO@$IMAGE_DIGEST")
  [[ "$new_image_id" =~ ^sha256:[a-f0-9]{64}$ ]] || exit 1
  [[ $("${compose[@]}" ps --all -q "$COMPONENT") == "$existing" ]] ||
    { echo 'Bootstrap slot changed before apply.' >&2; exit 1; }
fi

phase=forward
incoming=
[[ -z "$bootstrap_container" ]] || phase=bootstrap
if [[ -n "$production_smoke_sha" && -n "$base" ]]; then
  # Abort outside apply/rollback for problems that predate this release.
  live_baseline=$("${compose[@]}" ps -q "$COMPONENT")
  production_baseline "$live_baseline"
  stage_image "$IMAGE_DIGEST" "$RELEASE_SHA" ||
    { echo 'Could not stage the new Production image; current target unchanged.' >&2; exit 1; }
  production_baseline "$live_baseline"
  incoming=staged
fi
if apply_image "$IMAGE_DIGEST" "$RELEASE_SHA" "$VERSION" "$phase" "$incoming" && mv -f -- "$temp_dir/next.json" "$record"; then
  printf 'Deployed %s %s at %s.\n' "$COMPONENT" "$VERSION" "$IMAGE_DIGEST"
  exit 0
fi

if [[ -n "$bootstrap_container" ]]; then
  candidate=$("${compose[@]}" -f "$override" ps --all -q "$COMPONENT")
  if [[ "$candidate" =~ ^[0-9a-f]{12,64}$ && "$candidate" != "$existing" &&
       $(docker container inspect --format '{{.Image}} {{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.service"}} {{index .Config.Labels "io.roomscanner.release.version"}}' "$candidate") == "$new_image_id roomscanner-customer-deploy $COMPONENT $VERSION" ]]; then
    if docker container stop "$candidate" >/dev/null; then
      echo 'Bootstrap failed. Stopped the identified new component only; no release baseline was recorded.' >&2
    else
      echo 'Bootstrap failed and the new component could not be stopped; reconcile the guest before retrying.' >&2
    fi
  else
    echo 'Bootstrap failed. No newly created matching component was proved; no containers stopped. Reconcile before retrying.' >&2
  fi
  exit 1
fi

echo 'Deployment failed. Restoring the last successful target state.' >&2
if [[ -n "$base" ]]; then
  apply_image "$previous_digest" "$base" "$previous_version" rollback || { echo 'Automatic rollback failed.' >&2; exit 1; }
else
  "${compose[@]}" stop "$COMPONENT"
fi
exit 1
