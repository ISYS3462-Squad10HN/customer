#!/usr/bin/env bash
# Exercise the native Compose environment with synthetic settings and no real Docker.
set -euo pipefail
umask 077

deploy="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/deploy.sh"
export ROOMSCANNER_DEPLOY_ROOT
ROOMSCANNER_DEPLOY_ROOT=$(mktemp -d)
trap 'rm -rf -- "$ROOMSCANNER_DEPLOY_ROOT"' EXIT
cd "$ROOMSCANNER_DEPLOY_ROOT"
mkdir infra bin
touch infra/compose.{dev,deploy,vm,production-sandbox,production-mail-auth}.yml
printf '%s\n' backend-a > vm-role
for pair in REGISTRY:1 DATA_ADMIN:2 IDENTITY:3 DISCOVERY:4 COMMERCE:5 EVENT:6 NOTIFICATION:7 REVIEW:8; do
  printf '%s_PASSWORD=%048d\n' "${pair%:*}" "${pair#*:}"
done > base-env
printf 'GATEWAY_REDIS_PASSWORD=%048d\nCOMMERCE_CHECKOUT_ENABLED=true\n' 9 >> base-env

export PATH="$PWD/bin:$PATH"
cat > bin/docker <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
touch compose-contacted
[[ "$1" == compose ]]
file= operation=
while (( $# )); do
  case "$1" in
    --env-file) file=$2; shift ;;
    up) operation=up ;;
  esac
  shift
done
[[ "$file" == "$ROOMSCANNER_DEPLOY_ROOT/.env.vm" && "$operation" == up ]]
# Compose gives an exported shell value priority over --env-file. It must have
# been removed, leaving only the exact protected assignment (or default blank).
if [[ ${COMMERCE_PREMIUM_CHECKOUT_ORIGIN+x} ]]; then
  echo 'Inherited Premium checkout origin reached native Compose.' >&2
  exit 1
fi
[[ $(sed -n 's/^COMMERCE_PREMIUM_CHECKOUT_ORIGIN=//p' "$file") == "$EXPECTED_PREMIUM_ORIGIN" ]]
STUB
chmod 700 bin/docker

for mode in normal sandbox; do
  cp base-env mode-env
  if [[ "$mode" == sandbox ]]; then
    printf '%s\n' 'ROOMSCANNER_STRIPE_SANDBOX_ENABLED=true' >> mode-env
  fi
  for origin in absent '' 'https://portal.example' 'https://portal.example:8443' \
    'https://[2001:db8::1]:8443'; do
    cp mode-env .env.vm
    expected=$origin
    if [[ "$origin" == absent ]]; then
      expected=
    else
      printf 'COMMERCE_PREMIUM_CHECKOUT_ORIGIN=%s\n' "$origin" >> .env.vm
    fi
    if ! COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://inherited.example \
      EXPECTED_PREMIUM_ORIGIN="$expected" bash "$deploy" init-stores > check.log 2>&1; then
      cat check.log >&2
      exit 1
    fi
    [[ -e compose-contacted ]]
    rm compose-contacted
  done

  for invalid in 'duplicate:COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example' \
    'duplicate:export COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example' \
    'duplicate: COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example' \
    'duplicate:COMMERCE_PREMIUM_CHECKOUT_ORIGIN: https://other.example' \
    'duplicate:COMMERCE_PREMIUM_CHECKOUT_ORIGIN' \
    'single:export COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN: https://other.example' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN="https://other.example"' \
    "single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN='https://other.example'" \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN=${HOST_ORIGIN}' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example/${HOST_ORIGIN}' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example\extra' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://other.example # ambiguous' \
    'single:COMMERCE_PREMIUM_CHECKOUT_ORIGIN=http://other.example'; do
    cp mode-env .env.vm
    if [[ "$invalid" == duplicate:* ]]; then
      printf '%s\n' 'COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://portal.example' >> .env.vm
    fi
    printf '%s\n' "${invalid#*:}" >> .env.vm
    if COMMERCE_PREMIUM_CHECKOUT_ORIGIN=https://inherited.example \
      EXPECTED_PREMIUM_ORIGIN= bash "$deploy" init-stores > check.log 2>&1; then
      echo 'An ambiguous Premium checkout origin passed native validation.' >&2
      exit 1
    fi
    grep -Fq 'Invalid Production sandbox setting: COMMERCE_PREMIUM_CHECKOUT_ORIGIN.' check.log
    [[ ! -e compose-contacted ]]
    ! grep -Fq 'https://other.example' check.log
  done
done

echo 'Native Compose uses only the protected Premium checkout origin.'
