#!/usr/bin/env bash
# Synthetic native selection/precedence only. Docker is replaced, and no helper or host path is installed.
set -euo pipefail
umask 077
deploy="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/deploy.sh"
export ROOMSCANNER_DEPLOY_ROOT
ROOMSCANNER_DEPLOY_ROOT=$(mktemp -d)
trap 'rm -rf -- "$ROOMSCANNER_DEPLOY_ROOT"' EXIT
cd "$ROOMSCANNER_DEPLOY_ROOT"
mkdir infra bin
touch infra/compose.{dev,deploy,vm,ingress,production-sandbox,production-google-oauth}.yml
for pair in REGISTRY:1 DATA_ADMIN:2 IDENTITY:3 DISCOVERY:4 COMMERCE:5 EVENT:6 NOTIFICATION:7 REVIEW:8; do
  printf '%s_PASSWORD=%048d\n' "${pair%:*}" "${pair#*:}"
done > base-env
printf 'GATEWAY_REDIS_PASSWORD=%048d\n' 9 >> base-env
export PATH="$PWD/bin:$PATH"
cat > bin/docker <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
[[ "$1" == compose ]]
names=("${!ROOMSCANNER_PRODUCTION_GOOGLE_@}")
(( ${#names[@]} == 0 )) || { touch inherited-google; exit 1; }
identity=("${!ROOMSCANNER_IDENTITY_@}")
[[ ${#identity[@]} == 1 && ${identity[0]} == ROOMSCANNER_IDENTITY_SSO_ENABLED &&
   "$ROOMSCANNER_IDENTITY_SSO_ENABLED" == false ]] || { touch inherited-google; exit 1; }
operation= google=0 sandbox=0 mail_auth=0
for arg in "$@"; do
  case "$arg" in
    */compose.production-google-oauth.yml) google=1 ;;
    */compose.production-sandbox.yml) sandbox=1 ;;
    */compose.production-mail-auth.yml) mail_auth=1 ;;
    config|up|wait) operation=$arg ;;
  esac
done
case "$operation" in
  config) touch config-contacted; exit 1 ;;
  up|wait) [[ "$google" == 0 && "$sandbox" == "$EXPECT_SANDBOX" && "$mail_auth" == 0 ]]; touch up-contacted ;;
  *) exit 1 ;;
esac
STUB
chmod 700 bin/docker

prepare() {
  rm -f config-contacted up-contacted inherited-google
  printf '%s\n' "$1" > vm-role
  cp base-env .env.vm
  shift
  if (( $# )); then printf '%s\n' "$@" >> .env.vm; fi
}
run() {
  ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true \
  ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET=10.99.0.0/29 \
  ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP=10.99.0.2 \
  ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP=10.99.0.1 \
  ROOMSCANNER_IDENTITY_SSO_ENABLED=true \
  ROOMSCANNER_IDENTITY_GOOGLE_CLIENT_ID=inherited-fixture \
  ROOMSCANNER_IDENTITY_GOOGLE_CLIENT_SECRET=inherited-fixture \
  ROOMSCANNER_IDENTITY_MAIL_USERNAME=inherited-fixture \
  ROOMSCANNER_IDENTITY_MAIL_PASSWORD=inherited-fixture \
  EXPECT_SANDBOX="${1:-0}" bash "$deploy" init-stores > check.log 2>&1
}
reject_before_compose() {
  if run; then echo 'Invalid Google selection accepted.' >&2; exit 1; fi
  [[ ! -e config-contacted && ! -e up-contacted && ! -e inherited-google ]]
}
for role in backend-a backend-b; do
  prepare "$role"
  run
  [[ -e up-contacted && ! -e config-contacted && ! -e inherited-google ]]
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=false ROOMSCANNER_IDENTITY_SSO_ENABLED=false \
    ROOMSCANNER_IDENTITY_MAIL_USERNAME=ordinary-fixture-user ROOMSCANNER_IDENTITY_MAIL_PASSWORD=ordinary-fixture-password
  run
  [[ -e up-contacted && ! -e config-contacted && ! -e inherited-google ]]
  # Even when installed, this Identity release-only overlay cannot reach store setup.
  touch infra/compose.production-mail-auth.yml
  prepare "$role" ROOMSCANNER_IDENTITY_MAIL_USERNAME=ordinary-fixture-user ROOMSCANNER_IDENTITY_MAIL_PASSWORD=ordinary-fixture-password
  run
  [[ -e up-contacted && ! -e config-contacted && ! -e inherited-google ]]
  rm infra/compose.production-mail-auth.yml
  prepare "$role" ROOMSCANNER_STRIPE_SANDBOX_ENABLED=true ROOMSCANNER_IDENTITY_SSO_ENABLED=true \
    ROOMSCANNER_IDENTITY_MAIL_USERNAME=ordinary-fixture-user ROOMSCANNER_IDENTITY_MAIL_PASSWORD=ordinary-fixture-password
  run 1
  [[ -e up-contacted && ! -e config-contacted && ! -e inherited-google ]]
  for raw in 'ROOMSCANNER_IDENTITY_SSO_ENABLED=true' 'export ROOMSCANNER_IDENTITY_SSO_ENABLED=true' \
      'ROOMSCANNER_IDENTITY_SSO_ENABLED = "true"' 'ROOMSCANNER_IDENTITY_SSO_ENABLED: true'; do
    prepare "$role" "$raw"
    reject_before_compose
  done
  prepare "$role" ROOMSCANNER_IDENTITY_SSO_ENABLED=false ROOMSCANNER_IDENTITY_SSO_ENABLED=true
  reject_before_compose
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true ROOMSCANNER_STRIPE_SANDBOX_ENABLED=true
  reject_before_compose
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true
  reject_before_compose
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=false 'export ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true'
  reject_before_compose
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET=10.44.0.0/29 ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP=10.44.0.2 ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP=10.44.0.1 ROOMSCANNER_IDENTITY_SSO_ENABLED=true ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED=false
  reject_before_compose
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET=10.44.0.0/29 ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP=10.44.0.2 ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP=10.44.0.1
  # Valid, complete staged values still cannot select the overlay in any ordinary native path.
  reject_before_compose
  grep -Fq 'Production Google egress requires a separately reviewed configuration transition and rollback.' check.log
  for action in apply prerequisites; do
    args=()
    if [[ "$action" == prerequisites ]]; then args+=(--check-prerequisites); fi
    if bash "$deploy" "${args[@]}" not-a-release.json "$(printf '%040d' 1)" identity-service/v0.0.1 > check.log 2>&1; then
      echo 'Staged Production Google configuration permitted ordinary native release.' >&2; exit 1
    fi
    grep -Fq 'Production Google egress requires a separately reviewed configuration transition and rollback.' check.log
    [[ ! -e config-contacted && ! -e up-contacted && ! -e inherited-google && ! -e deployed ]]
  done
  # The normal SSO flag alone cannot evade the missing configuration lifecycle.
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=false ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED=true ROOMSCANNER_IDENTITY_SSO_ENABLED=true
  reject_before_compose
  grep -Fq 'Production Google sign-in is held until the reviewed configuration transition and rollback.' check.log
done
for role in infra web; do
  prepare "$role" ROOMSCANNER_PRODUCTION_GOOGLE_EGRESS_ENABLED=true
  reject_before_compose
done
printf '%s\n' 'Production Google overlay and SSO are staged only; ordinary native release cannot select them before reviewed configuration recovery.'
printf '%s\n' 'Store initialization never selects or requires the separate ordinary Identity SMTP overlay.'
