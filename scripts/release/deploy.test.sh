#!/usr/bin/env bash
set -euo pipefail
umask 077

deploy="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/deploy.sh"
export ROOMSCANNER_DEPLOY_ROOT
ROOMSCANNER_DEPLOY_ROOT=$(mktemp -d)
trap 'rm -rf -- "$ROOMSCANNER_DEPLOY_ROOT"' EXIT
cd "$ROOMSCANNER_DEPLOY_ROOT"
mkdir infra bin
touch infra/compose.{dev,deploy,vm}.yml
printf '%s\n' backend-a > vm-role
printf 'REGISTRY_PASSWORD=%048d\nCOMMERCE_PASSWORD=%048d\n' 1 2 > .env.vm

export PATH="$PWD/bin:$PATH"
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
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
grep -Fq 'Configure a unique 48-character hexadecimal value for DATA_ADMIN_PASSWORD' check.log
cp .env.vm original-env
for name in DATA_ADMIN IDENTITY DISCOVERY EVENT NOTIFICATION REVIEW; do
  printf '%s_PASSWORD=%048d\n' "$name" 3 >> .env.vm
done
printf '%s\n' 'export DATA_ADMIN_PASSWORD=' >> .env.vm
reject_before_docker init-stores
grep -Fq 'Configure a unique 48-character hexadecimal value for DATA_ADMIN_PASSWORD' check.log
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
rm deployed/commerce-service.json
printf '#!/usr/bin/env bash\nexit 0\n' > bin/gh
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
      case "$reference" in
        *@"$INITIAL_DIGEST") printf '%s\n' "$INITIAL_SHA" ;;
        *@"$NEXT_DIGEST") printf '%s\n' "$NEXT_SHA" ;;
        *) exit 1 ;;
      esac
    fi
    ;;
  pull:*) touch unexpected-pull; exit 1 ;;
  compose:*)
    [[ "${REGISTRY_PASSWORD:-}" == "$(printf '%048d' 1)" && "${COMMERCE_PASSWORD:-}" == "$(printf '%048d' 2)" ]]
    for arg in "$@"; do
      case "$arg" in
        */image.yml) override="$arg" ;;
        up) sed -nE 's/.*@(sha256:[a-f0-9]{64})".*/\1/p' "$override" > active-digest; exit ;;
        ps)
          if [[ -s active-digest ]]; then printf '%064d\n' 1; fi
          exit 0 ;;
      esac
    done
    exit 1 ;;
  run:*)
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
[[ $(<active-digest) == "$INITIAL_DIGEST" && ! -e unexpected-pull ]]
echo 'VM deployment records a healthy digest and restores it after a failed readiness check.'
