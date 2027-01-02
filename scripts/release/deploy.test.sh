#!/usr/bin/env bash
set -euo pipefail
umask 077

deploy="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/deploy.sh"
bash "$(dirname -- "$deploy")/test_native_premium_origin.sh"
export ROOMSCANNER_DEPLOY_ROOT
ROOMSCANNER_DEPLOY_ROOT=$(mktemp -d)
trap 'rm -rf -- "$ROOMSCANNER_DEPLOY_ROOT"' EXIT
cd "$ROOMSCANNER_DEPLOY_ROOT"
mkdir infra bin
touch infra/compose.{dev,deploy,vm,production-mail-auth}.yml
printf '%s\n' backend-a > vm-role
printf 'REGISTRY_PASSWORD=%048d\nCOMMERCE_PASSWORD=%048d\n' 1 2 > .env.vm

export PATH="$PWD/bin:$PATH"
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
[[ ! ${REGISTRY_PASSWORD+x} && ! ${COMMERCE_PASSWORD+x} ]] || exit 98
printf '%s\n' "$@" > attestation-args
exit 1
STUB
cat > bin/docker <<'STUB'
#!/usr/bin/env bash
touch docker-contacted
exit 1
STUB
chmod 700 bin/{gh,docker}

git init -q
git -c user.name=Test -c user.email=test@example.invalid commit -q --allow-empty -m deployed
earlier=$(git rev-parse HEAD)
git -c user.name=Test -c user.email=test@example.invalid commit -q --allow-empty -m approved
approved=$(git rev-parse HEAD)
git update-ref refs/remotes/origin/main "$approved"
image=ghcr.io/isys3462-squad10hn/customer-commerce-service
digest="sha256:$(printf '%064d' 1)"
jq -n --arg commit "$approved" --arg image "$image" --arg digest "$digest" \
  '{component: "commerce-service", version: "v1.2.3", commit: $commit, image: $image, digest: $digest}' > manifest.json

reject_before_docker() {
  if bash "$deploy" "$@" > check.log 2>&1; then
    echo 'An untrusted release passed validation.' >&2
    exit 1
  fi
  [[ ! -e docker-contacted ]]
}

reject_before_docker init-stores
grep -Fq 'Invalid or duplicate required native configuration entry: DATA_ADMIN_PASSWORD' check.log
cp .env.vm original-env
for name in DATA_ADMIN IDENTITY DISCOVERY EVENT NOTIFICATION REVIEW; do
  printf '%s_PASSWORD=%048d\n' "$name" 3 >> .env.vm
done
printf '%s\n' 'export DATA_ADMIN_PASSWORD=' >> .env.vm
reject_before_docker init-stores
grep -Fq 'Invalid or duplicate required native configuration entry: DATA_ADMIN_PASSWORD' check.log
mv original-env .env.vm

# All assignments are valid and present: equality, not syntax, must stop Compose.
cp .env.vm original-env
for pair in DATA_ADMIN:3 IDENTITY:4 DISCOVERY:5 EVENT:6 NOTIFICATION:7 REVIEW:8; do
  printf '%s_PASSWORD=%048d\n' "${pair%:*}" "${pair#*:}" >> .env.vm
done
cp .env.vm unique-env
assert_duplicate_rejected() {
  local first=$1 second=$2 value=$3
  sed -E "s/^$second=.*/$second=$value/" unique-env > .env.vm
  reject_before_docker init-stores
  grep -Fq "Configure different .env.vm values for $first and $second." check.log
  if grep -Fq -- "$value" check.log; then
    echo 'Credential validation printed a secret value.' >&2
    exit 1
  fi
}
assert_duplicate_rejected DATA_ADMIN_PASSWORD COMMERCE_PASSWORD "$(printf '%048d' 3)"
assert_duplicate_rejected IDENTITY_PASSWORD REVIEW_PASSWORD "$(printf '%048d' 4)"
assert_duplicate_rejected REGISTRY_PASSWORD DISCOVERY_PASSWORD "$(printf '%048d' 1)"
cp unique-env .env.vm
# The default Docker stub fails, but distinct values must reach it.
if bash "$deploy" init-stores > check.log 2>&1; then
  echo 'The failing Docker stub unexpectedly succeeded.' >&2
  exit 1
fi
[[ -f docker-contacted ]]
rm docker-contacted
mv original-env .env.vm
echo 'VM store initialization rejects reused passwords without revealing values.'

tag=commerce-service/v1.2.3
# The precheck validates synthetic settings without entering the deployment path.
printf 'EVENT_PASSWORD=%064d\n' 3 >> .env.vm
cat > check-env.sh <<'STUB'
trap '[[ ! ${REGISTRY_PASSWORD+x} && ! ${COMMERCE_PASSWORD+x} ]] || exit 98' EXIT
STUB
BASH_ENV="$PWD/check-env.sh" bash "$deploy" --check-prerequisites manifest.json "$approved" "$tag" > check.log
grep -Fxq 'native prerequisites passed' check.log
[[ ! -e deployed && ! -e docker-contacted && ! -e attestation-args ]]
cp .env.vm before-sandbox
touch infra/compose.production-sandbox.yml
cat >> .env.vm <<'ENV'
ROOMSCANNER_STRIPE_SANDBOX_ENABLED=true
STRIPE_SECRET_KEY=sk_test_fixture
STRIPE_PUBLISHABLE_KEY=pk_test_fixture
COMMERCE_WEBHOOK_SECRET=whsec_fixture
COMMERCE_CHECKOUT_ENABLED=true
ROOMSCANNER_SANDBOX_COMMERCE_JDBC_URL=jdbc:postgresql://10.0.0.2:5432/commerce_sandbox
ENV
printf 'GATEWAY_COMMERCE_SECRET=%048d\n' 9 >> .env.vm
printf 'ROOMSCANNER_SANDBOX_COMMERCE_DB_PASSWORD=%064d\n' 10 >> .env.vm
cp .env.vm sandbox-env
bash "$deploy" --check-prerequisites manifest.json "$approved" "$tag" > check.log
grep -Fxq 'native prerequisites passed' check.log
sed 's/^STRIPE_SECRET_KEY=.*/STRIPE_SECRET_KEY=sk_live_fixture/' sandbox-env > .env.vm
reject_before_docker --check-prerequisites manifest.json "$approved" "$tag"
grep -Fq 'Invalid Production sandbox setting: STRIPE_SECRET_KEY' check.log
! grep -Fq 'sk_live_fixture' check.log
cp sandbox-env .env.vm
printf '%s\n' 'ROOMSCANNER_STRIPE_SANDBOX_ENABLED=false' >> .env.vm
reject_before_docker --check-prerequisites manifest.json "$approved" "$tag"
grep -Fq 'Invalid Production sandbox setting: ROOMSCANNER_STRIPE_SANDBOX_ENABLED' check.log
mv before-sandbox .env.vm
rm sandbox-env
echo 'Production sandbox preflight rejects live keys and duplicate opt-in settings.'
reject_before_docker manifest.json 3400000000000000000000000000000000000000 "$tag"
[[ ! -e attestation-args ]]
reject_before_docker manifest.json "$approved" commerce-service/v1.2.4
[[ ! -e attestation-args ]]
jq '.image = "ghcr.io/unrelated/customer-commerce-service"' manifest.json > wrong-package.json
reject_before_docker wrong-package.json "$approved" "$tag"
[[ ! -e attestation-args ]]
printf '%s\n' backend-b > vm-role
reject_before_docker manifest.json "$approved" "$tag"
[[ ! -e attestation-args ]]
printf '%s\n' backend-a > vm-role
chmod 644 .env.vm
reject_before_docker manifest.json "$approved" "$tag"
[[ ! -e attestation-args ]]
chmod 600 .env.vm

reject_before_docker manifest.json "$approved" "$tag"
diff -u <(printf '%s\n' attestation verify "oci://$image@$digest" \
  --repo ISYS3462-Squad10HN/customer \
  --signer-workflow ISYS3462-Squad10HN/customer/.github/workflows/release.yml \
  --deny-self-hosted-runners --source-digest "$approved" --source-ref refs/tags/commerce-service/v1.2.3) attestation-args
grep -Fq 'Could not verify release image provenance.' check.log
[[ ! -e deployed/commerce-service.json ]]

# A higher release version cannot roll code back beneath a deployed commit.
rm -f attestation-args
cp manifest.json deployed/commerce-service.json
jq --arg earlier "$earlier" '.version = "v2.0.0" | .commit = $earlier' manifest.json > older-code.json
reject_before_docker older-code.json "$earlier" commerce-service/v2.0.0
[[ ! -e attestation-args ]]
grep -Fq 'descend from the deployed commit' check.log
echo 'VM deployment rejects untrusted releases before contacting Docker.'

# Model a reachable local Docker daemon and an unavailable registry.
# These shell values must not reach Compose, including rollback. The only Identity shell setting is forced false SSO.
export ROOMSCANNER_IDENTITY_SSO_ENABLED=true ROOMSCANNER_IDENTITY_GOOGLE_CLIENT_ID=inherited
export ROOMSCANNER_IDENTITY_GOOGLE_CLIENT_SECRET=inherited-not-a-secret
export ROOMSCANNER_IDENTITY_GOOGLE_REDIRECT_URI=https://inherited.example/sign-in/complete
rm deployed/commerce-service.json
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
[[ ! ${REGISTRY_PASSWORD+x} && ! ${COMMERCE_PASSWORD+x} && ! ${EVENT_PASSWORD+x} ]]
STUB
export INITIAL_DIGEST="$digest" INITIAL_SHA="$approved"
export NEXT_DIGEST NEXT_SHA
NEXT_DIGEST="sha256:$(printf '%064d' 2)"
git -c user.name=Test -c user.email=test@example.invalid commit -q --allow-empty -m next
NEXT_SHA=$(git rev-parse HEAD)
git update-ref refs/remotes/origin/main "$NEXT_SHA"
cat > bin/docker <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
case "$1:$2" in
  image:inspect)
    reference=${!#}
    if [[ "$3" == --format ]]; then
      if [[ "$4" == '{{.Id}}' ]]; then printf '%s\n' "${reference##*@}"; exit; fi
      case "$reference" in
        *@"$INITIAL_DIGEST") printf '%s\n' "$INITIAL_SHA" ;;
        *@"$NEXT_DIGEST") printf '%s\n' "$NEXT_SHA" ;;
        *) exit 1 ;;
      esac
    fi
    ;;
  container:inspect) [[ "$3" == --format && "$4" == '{{.Image}} {{.State.Running}}' ]]; printf '%s true\n' "$(<active-digest)" ;;
  pull:*) touch unexpected-pull; exit 1 ;;
  compose:*)
    [[ "${REGISTRY_PASSWORD:-}" == "$(printf '%048d' 1)" && "${COMMERCE_PASSWORD:-}" == "$(printf '%048d' 2)" ]]
    [[ ! ${EVENT_PASSWORD+x} && ! ${DATA_ADMIN_PASSWORD+x} && ! ${IDENTITY_PASSWORD+x} ]]
    [[ ! ${DISCOVERY_PASSWORD+x} && ! ${NOTIFICATION_PASSWORD+x} && ! ${REVIEW_PASSWORD+x} ]]
    inherited=("${!ROOMSCANNER_IDENTITY_@}")
    [[ ${#inherited[@]} == 1 && ${inherited[0]} == ROOMSCANNER_IDENTITY_SSO_ENABLED &&
       "$ROOMSCANNER_IDENTITY_SSO_ENABLED" == false ]] || { touch inherited-identity; exit 1; }
    for arg in "$@"; do
      case "$arg" in
        */image.yml) override="$arg" ;;
        up) touch compose-mutation; sed -nE 's/.*@(sha256:[a-f0-9]{64})".*/\1/p' "$override" > active-digest; exit ;;
        ps)
          if [[ -s active-digest ]]; then printf '%064d\n' 1; fi
          exit 0 ;;
      esac
    done
    exit 1 ;;
  run:*)
    if [[ ${!#} == --version ]]; then
      [[ " $* " == *" --pull never --network none "* && ! -e fail-readiness-helper ]] || exit 1
      exit 0
    fi
    if [[ -e unhealthy-baseline ]]; then echo '{"status":"DOWN"}'; exit; fi
    if [[ $(<active-digest) == "$INITIAL_DIGEST" ]]; then
      printf '%s\n' '{"status":"UP"}'
    else
      printf '%s\n' '{"status":"DOWN"}'
    fi
    ;;
  *) exit 1 ;;
esac
STUB

bash "$deploy" manifest.json "$approved" "$tag" > check.log 2>&1
jq -e --arg digest "$INITIAL_DIGEST" '.digest == $digest' deployed/commerce-service.json >/dev/null
cp deployed/commerce-service.json known-good.json
jq --arg commit "$NEXT_SHA" --arg digest "$NEXT_DIGEST" \
  '.version = "v1.2.4" | .commit = $commit | .digest = $digest' manifest.json > next.json
reject_before_docker next.json "$NEXT_SHA" commerce-service/v1.2.4
grep -Fq 'Restoring the last successful target state' check.log
cmp known-good.json deployed/commerce-service.json
[[ $(<active-digest) == "$INITIAL_DIGEST" && ! -e unexpected-pull && ! -e inherited-identity ]]
echo 'VM deployment records a healthy digest and restores it after a failed readiness check.'

# Production requires an exact compatible approval and verified dependency hooks.
mkdir -m 700 production-probes
printf '%s\n' production > deployment-environment
for dependency in registry postgres redis kafka; do
  cat > "production-probes/$dependency" <<'PROBE'
#!/usr/bin/env bash
set -eu
[[ $# == 1 && "$1" == commerce-service ]]
name=$(basename -- "$0")
printf '%s\n' "$name" >> probe-calls
[[ "${FAILED_PROBE:-}" != "$name" ]]
version=v1.2.3
[[ "${SKEW_PROBE:-}" != "$name" ]] || version=v1.2.4
printf '{"status":"healthy","kind":"registry-manifest","digest":"sha256:%064d","version":"%s"}\n' 99 "$version"
PROBE
  chmod 500 "production-probes/$dependency"
done
cat > production-probes/release-smoke <<'SMOKE'
#!/usr/bin/env bash
set -euo pipefail
[[ $# == 7 && "$2" == commerce-service && "$3" =~ ^[0-9]{64}$ && "$5" =~ ^[0-9a-f]{40}$ && "$7" == SMOKE-PLAN-01 ]]
[[ ! ${GH_TOKEN+x} && ! ${GITHUB_TOKEN+x} && ! ${REGISTRY_PASSWORD+x} ]]
case "$1" in
  bootstrap) [[ ! -e deployed/commerce-service.json ]] ;;
  forward|rollback) cmp -s known-good.json deployed/commerce-service.json ;;
  *) exit 1 ;;
esac
printf '%s\n' "$1" >> smoke-calls
[[ ! -e "fail-smoke-$1" ]]
digest=$4
[[ ! -e wrong-smoke-proof ]] || digest="sha256:$(printf '%064d' 88)"
jq -nc --arg phase "$1" --arg component "$2" --arg container "$3" --arg digest "$digest" --arg scope "$7" \
  '{status:"passed",phase:$phase,component:$component,container:$container,digest:$digest,scope:$scope}'
SMOKE
chmod 500 production-probes/release-smoke
new_plan() {
  local compatibility=$1 ttl=$2 wanted_role=${3:-backend-a}
  local now registry postgres redis kafka smoke
  now=$(date -u +%s)
  registry=$(sha256sum < production-probes/registry)
  postgres=$(sha256sum < production-probes/postgres)
  redis=$(sha256sum < production-probes/redis)
  kafka=$(sha256sum < production-probes/kafka)
  smoke=$(sha256sum < production-probes/release-smoke)
  jq -n --arg c "$compatibility" --arg sha "$approved" --arg digest "$digest" --arg tag "$tag" \
    --arg role "$wanted_role" --argjson expires "$((now + ttl))" \
    --arg rp "${registry%% *}" --arg pp "${postgres%% *}" --arg dp "${redis%% *}" --arg kp "${kafka%% *}" \
    --arg smoke "${smoke%% *}" --arg peer "sha256:$(printf '%064d' 99)" '
    def probe($sha): {kind:"registry-manifest",sha256:$sha,digest:$peer,version:"v1.2.3"};
    {compatibility:$c,commit:$sha,digest:$digest,expires:$expires,probes:{registry:probe($rp),postgres:probe($pp),redis:probe($dp),kafka:probe($kp)},
      smoke:{sha256:$smoke,scope:"SMOKE-PLAN-01"},review:"DEMO-REVIEW-01",forwardEvidence:"FORWARD-01",rollbackEvidence:"ROLLBACK-01",rollbackDigest:$digest,role:$role,tag:$tag}' > production-release.json
}
rm -f active-digest
assert_prod_refused() {
  if "$@" > check.log 2>&1; then echo 'Unsafe Production preflight succeeded.' >&2; exit 1; fi
  [[ ! -e active-digest ]]
}
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'Production marker and approval' check.log
new_plan coordinated 300
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'separate reviewed ordered rollout plan' check.log
[[ ! -e probe-calls ]]
new_plan rolling-compatible -1
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'expired or not for this exact release and role' check.log
new_plan rolling-compatible 300 backend-b
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'expired or not for this exact release and role' check.log
new_plan rolling-compatible 300
jq 'del(.probes.kafka)' production-release.json > bad-approval
mv bad-approval production-release.json
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'missing a required dependency probe' check.log
[[ ! -e probe-calls ]]
new_plan rolling-compatible 300
mv production-probes/kafka production-probes/kafka.real
ln -s kafka.real production-probes/kafka
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'not provisioned: kafka' check.log
rm production-probes/kafka
mv production-probes/kafka.real production-probes/kafka
new_plan rolling-compatible 300
chmod 700 production-probes/kafka
printf '\n' >> production-probes/kafka
chmod 500 production-probes/kafka
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'differs from approved revision: kafka' check.log
[[ ! -e probe-calls ]]
new_plan rolling-compatible 300
assert_prod_refused env FAILED_PROBE=redis bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'dependency not proven healthy: redis' check.log
diff -u <(printf '%s\n' registry postgres redis) probe-calls
rm probe-calls
assert_prod_refused env SKEW_PROBE=redis bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'image or version differs from approval: redis' check.log
diff -u <(printf '%s\n' registry postgres redis) probe-calls
rm probe-calls
mv production-probes/release-smoke production-probes/release-smoke.real
ln -s release-smoke.real production-probes/release-smoke
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'cross-service smoke hook is not securely provisioned' check.log
rm production-probes/release-smoke
mv production-probes/release-smoke.real production-probes/release-smoke
chmod 700 production-probes/release-smoke
printf '\n' >> production-probes/release-smoke
chmod 500 production-probes/release-smoke
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
grep -Fq 'cross-service smoke hook differs from its approved revision' check.log
[[ ! -e probe-calls && ! -e smoke-calls ]]
new_plan rolling-compatible 300
rm -f compose-mutation
assert_baseline_refused() {
  if bash "$deploy" manifest.json "$approved" "$tag" > check.log 2>&1; then
    echo 'Unsafe Production baseline passed.' >&2; exit 1
  fi
  grep -Fq "$1" check.log
  [[ ! -e compose-mutation && ! -e unexpected-pull && ! -e smoke-calls ]]
  cmp known-good.json deployed/commerce-service.json
  rm -f probe-calls
}
assert_baseline_refused 'Pre-existing Production baseline is not running'
printf '%s
' "$NEXT_DIGEST" > active-digest
assert_baseline_refused 'Pre-existing Production baseline image or revision drifted'
printf '%s
' "$INITIAL_DIGEST" > active-digest
touch unhealthy-baseline
assert_baseline_refused 'Pre-existing Production baseline is not ready'
rm unhealthy-baseline
GH_TOKEN=test GITHUB_TOKEN=test bash "$deploy" manifest.json "$approved" "$tag" > check.log 2>&1
diff -u <(printf '%s\n' registry postgres redis kafka) probe-calls
[[ $(<active-digest) == "$INITIAL_DIGEST" ]]
diff -u <(printf '%s\n' forward) smoke-calls
rm smoke-calls
# Forward readiness succeeds but integration fails. Rollback cannot be reported successful until its own smoke passes.
jq --arg sha "$NEXT_SHA" --arg digest "$NEXT_DIGEST" --arg tag commerce-service/v1.2.4   '.commit=$sha | .digest=$digest | .tag=$tag' production-release.json > candidate-approval
mv candidate-approval production-release.json
# In this case both target images satisfy container readiness.
sed -i 's/if \[\[ $(<active-digest) == "$INITIAL_DIGEST" \]\]; then/if true; then/' bin/docker
touch fail-smoke-forward
assert_prod_refused_with_runtime() {
  if "$@" > check.log 2>&1; then echo 'Failed Production smoke was treated as success.' >&2; exit 1; fi
  cmp known-good.json deployed/commerce-service.json
}
assert_prod_refused_with_runtime bash "$deploy" next.json "$NEXT_SHA" commerce-service/v1.2.4
diff -u <(printf '%s\n' forward rollback) smoke-calls
grep -Fq 'cross-service smoke failed (forward)' check.log
! grep -Fq 'Automatic rollback failed' check.log || exit 1
[[ $(<active-digest) == "$INITIAL_DIGEST" ]]
rm smoke-calls
touch fail-smoke-rollback
assert_prod_refused_with_runtime bash "$deploy" next.json "$NEXT_SHA" commerce-service/v1.2.4
diff -u <(printf '%s\n' forward rollback) smoke-calls
grep -Fq 'cross-service smoke failed (rollback)' check.log
grep -Fq 'Automatic rollback failed' check.log
rm smoke-calls fail-smoke-forward fail-smoke-rollback
echo 'Production requires compatible exact approval and a healthy approved probe set before Compose apply.'

# Bootstrap may replace only the explicitly approved slot. Random old images never become release records.
rm -f deployed/commerce-service.json active-digest
export OLD_CONTAINER="$(printf '%064d' 4)" NEW_CONTAINER="$(printf '%064d' 5)" CONFIG_HASH="$(printf '%064d' 6)"
export NEW_IMAGE="sha256:$(printf '%064d' 7)"
cat > bin/docker <<'BOOTSTRAP_DOCKER'
#!/usr/bin/env bash
set -euo pipefail
case "$1:$2" in
  image:inspect)
    if [[ ${!#} == curlimages/curl:* && -e missing-readiness-helper ]]; then exit 1; fi
    if [[ "$3" == --format ]]; then
      case "$4" in '{{.Id}}') printf '%s\n' "$NEW_IMAGE" ;; *) printf '%s\n' "$INITIAL_SHA" ;; esac
    fi ;;
  container:inspect)
    if [[ "$4" == '{{.Image}} {{.State.Running}}' ]]; then
      printf '%s true\n' "${WRONG_IMAGE:-$NEW_IMAGE}"
      exit
    fi
    case "${!#}" in
      "$OLD_CONTAINER") printf '%s roomscanner-customer-deploy commerce-service\n' "$CONFIG_HASH" ;;
      "$NEW_CONTAINER") printf '%s roomscanner-customer-deploy commerce-service v1.2.3\n' "${WRONG_IMAGE:-$NEW_IMAGE}" ;;
      *) exit 1 ;;
    esac ;;
  container:stop) printf '%s\n' "$3" > stopped ;;
  compose:*)
    for arg in "$@"; do
      case "$arg" in
        --hash) printf 'commerce-service %s\n' "$CONFIG_HASH"; exit ;;
        up)
          [[ " $* " == *" --no-deps "* && " $* " == *" --no-build "* && " $* " == *" --pull never "* ]]
          touch attempted
          if [[ "${UP_FAIL_BEFORE_REPLACE:-0}" == 1 ]]; then exit 1; fi
          printf '%s\n' "$NEW_CONTAINER" > live-container
          exit ;;
        ps)
          if [[ -e swap-after-smoke && -e smoke-calls ]]; then printf '%s\n' "$OLD_CONTAINER"; exit; fi
          if [[ -s live-container ]]; then cat live-container; fi
          exit ;;
      esac
    done
    exit 1 ;;
  run:*)
    if [[ ${!#} == --version ]]; then
      [[ " $* " == *" --pull never --network none "* && ! -e fail-readiness-helper ]] || exit 1
    elif [[ "${BOOTSTRAP_HEALTHY:-0}" == 1 ]]; then echo '{"status":"UP"}'; else echo '{"status":"DOWN"}'; fi ;;
  pull:*) touch unexpected-pull; exit 1 ;;
  *) exit 1 ;;
esac
BOOTSTRAP_DOCKER
chmod 700 bin/docker
bootstrap_plan() {
  new_plan rolling-compatible 300
  jq --arg target "$1" 'del(.rollbackDigest,.rollbackEvidence) |
      .compatibility="bootstrap" | .bootstrapPlan="FIRST-RELEASE-PLAN-01" |
      .bootstrapTarget=$target' production-release.json > candidate-approval
  mv candidate-approval production-release.json
}
printf '%s\n' "$OLD_CONTAINER" > live-container
bootstrap_plan "$OLD_CONTAINER"
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag"
[[ ! -e attempted ]]
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$NEW_CONTAINER"
[[ ! -e attempted ]]
bootstrap_plan none
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag" --bootstrap none
grep -Fq 'slot is not empty' check.log
[[ ! -e attempted ]]
bootstrap_plan "$OLD_CONTAINER"
touch missing-readiness-helper
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
grep -Fq 'Pinned readiness image is not staged' check.log
[[ ! -e attempted && ! -e unexpected-pull && ! -e deployed/commerce-service.json ]]
rm missing-readiness-helper
touch fail-readiness-helper
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
grep -Fq 'Pinned readiness image cannot run offline' check.log
[[ ! -e attempted && ! -e unexpected-pull && ! -e deployed/commerce-service.json ]]
rm fail-readiness-helper
assert_prod_refused env UP_FAIL_BEFORE_REPLACE=1 bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
[[ ! -e stopped && $(<live-container) == "$OLD_CONTAINER" && ! -e deployed/commerce-service.json ]]
assert_prod_refused env WRONG_IMAGE="sha256:$(printf '%064d' 88)" bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
[[ ! -e stopped && ! -e deployed/commerce-service.json ]]
printf '%s\n' "$OLD_CONTAINER" > live-container
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
[[ $(<stopped) == "$NEW_CONTAINER" && ! -e deployed/commerce-service.json ]]
printf '%s\n' "$OLD_CONTAINER" > live-container
rm stopped
[[ ! -e smoke-calls ]]
touch fail-smoke-bootstrap
assert_prod_refused env BOOTSTRAP_HEALTHY=1 bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
grep -Fq 'cross-service smoke failed (bootstrap)' check.log
[[ $(<stopped) == "$NEW_CONTAINER" && ! -e deployed/commerce-service.json ]]
diff -u <(printf '%s\n' bootstrap) smoke-calls
printf '%s\n' "$OLD_CONTAINER" > live-container
rm stopped fail-smoke-bootstrap smoke-calls
touch wrong-smoke-proof
assert_prod_refused env BOOTSTRAP_HEALTHY=1 bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
grep -Fq 'did not attest the expected target and scope (bootstrap)' check.log
[[ $(<stopped) == "$NEW_CONTAINER" && ! -e deployed/commerce-service.json ]]
printf '%s\n' "$OLD_CONTAINER" > live-container
rm stopped wrong-smoke-proof smoke-calls
touch swap-after-smoke
assert_prod_refused env BOOTSTRAP_HEALTHY=1 bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
grep -Fq 'candidate changed during cross-service smoke' check.log
[[ ! -e stopped && ! -e deployed/commerce-service.json ]]
printf '%s\n' "$OLD_CONTAINER" > live-container
rm swap-after-smoke smoke-calls
BOOTSTRAP_HEALTHY=1 bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER" > check.log 2>&1
[[ ! -e stopped ]]
diff -u <(printf '%s\n' bootstrap) smoke-calls
jq -e --arg digest "$digest" '.digest == $digest' deployed/commerce-service.json >/dev/null
assert_prod_refused bash "$deploy" manifest.json "$approved" "$tag" --bootstrap "$OLD_CONTAINER"
grep -Fq 'official release is already recorded' check.log
new_plan rolling-compatible 300
BOOTSTRAP_HEALTHY=1 bash "$deploy" manifest.json "$approved" "$tag" > check.log 2>&1
echo 'Bootstrap exact-target and stop-only-new rules verified; first healthy release establishes the normal baseline.'

# An offline host must verify the signed package name as well as the local bytes.
verify="$(dirname -- "$deploy")/verify-image.sh"
mkdir -m 700 production-trust production-evidence
printf 'fixture\n' > production-trust/roots.jsonl
hash=$(sha256sum < production-trust/roots.jsonl)
hash=${hash%% *}
cp production-trust/roots.jsonl "production-evidence/$hash.manifest"
cp production-trust/roots.jsonl "production-evidence/$hash.jsonl"
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
set -eu
[[ "$1 $2" == 'attestation verify' && "$3" == "$PWD/production-evidence/$HASH.manifest" ]]
[[ "$4" == --bundle && "$5" == "$PWD/production-evidence/$HASH.jsonl" ]]
[[ "$6" == --custom-trusted-root && "$7" == "$PWD/production-trust/roots.jsonl" ]]
jq -cn --arg sha "$HASH" '[{verificationResult:{statement:{subject:[{name:"example/web",digest:{sha256:$sha}}]}}}]'
STUB
export HASH="$hash"
offline() { bash "$verify" "$1" "sha256:$hash" "$approved" web/v1.0.0; }
offline example/web
if offline example/wrong; then exit 1; fi
printf 'modified\n' > "production-evidence/$hash.manifest"
if offline example/web; then exit 1; fi
cp production-trust/roots.jsonl "production-evidence/$hash.manifest"
chmod 644 production-trust/roots.jsonl
if offline example/web; then exit 1; fi
echo 'Offline evidence rejects a different package, changed manifest and unsafe trust file.'
