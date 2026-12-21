#!/usr/bin/env bash
# Model only the existing Infrastructure policy. All Docker and gh operations are stubbed.
set -euo pipefail
umask 077
deploy="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/deploy.sh"
export ROOMSCANNER_DEPLOY_ROOT
ROOMSCANNER_DEPLOY_ROOT=$(mktemp -d)
trap 'rm -rf -- "$ROOMSCANNER_DEPLOY_ROOT"' EXIT
cd -- "$ROOMSCANNER_DEPLOY_ROOT"
mkdir -m 700 infra bin production-probes
touch infra/compose.{dev,deploy,vm}.yml
printf 'production\n' > deployment-environment
printf 'infra\n' > vm-role
printf 'REGISTRY_PASSWORD=%048d\n' 1 > .env.vm
git init -q
git -c user.name=Test -c user.email=test@example.invalid commit -q --allow-empty -m approved
export DEPLOY_TEST_SHA
DEPLOY_TEST_SHA=$(git rev-parse HEAD)
git update-ref refs/remotes/origin/main "$DEPLOY_TEST_SHA"
export PATH="$PWD/bin:$PATH"
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
[[ $1 == attestation && $2 == verify && $3 == oci://ghcr.io/isys3462-squad10hn/customer-* ]]
printf '%s\n' "$*" >> attestation-calls
STUB
cat > bin/docker <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
case "$1:$2" in
  image:inspect)
    if [[ ${!#} == curlimages/curl:* && -e missing-readiness-helper ]]; then exit 1; fi
    if [[ "$3" == --format ]]; then
      if [[ "$4" == '{{.Id}}' ]]; then reference=${!#}; printf '%s\n' "${reference##*@}"
      else printf '%s\n' "$DEPLOY_TEST_SHA"; fi
    fi ;;
  inspect:--type)
    id=${!#}
    component=$(<"component-$id")
    printf '%064d roomscanner-customer-deploy %s\n' 9 "$component" ;;
  container:inspect)
    id=${!#}
    component=$(<"component-$id")
    if [[ $4 == '{{.Image}} {{.State.Running}}' ]]; then
      printf '%s true\n' "$(<"dg-$component")"
    elif [[ $4 == *'com.docker.compose.config-hash'* ]]; then
      printf '%064d roomscanner-customer-deploy %s\n' 9 "$component"
    else
      printf '%s roomscanner-customer-deploy %s v1.2.3\n' "$(<"dg-$component")" "$component"
    fi ;;
  container:stop)
    printf '%s\n' "$3" >> stopped
    touch "not-running-$3" ;;
  compose:*)
    component=${!#}
    for arg in "$@"; do
      case "$arg" in
        --hash) printf '%s %064d\n' "$component" 9; exit ;;
        */image.yml) override="$arg" ;;
        up)
          [[ " $* " == *" --no-deps "* && " $* " == *" --no-build "* && " $* " == *" --pull never "* ]]
          printf '%s\n' "$component" >> applied
          case "$component" in service-registry) n=12 ;; api-gateway) n=22 ;; *) exit 1 ;; esac
          printf -v id '%064d' "$n"
          printf '%s\n' "$id" > "slot-$component"
          printf '%s\n' "$component" > "component-$id"
          awk -v wanted="  $component:" '$0==wanted { getline; sub(/^.*@/, ""); sub(/".*$/, ""); print; exit }' "$override" > "dg-$component"
          exit ;;
        ps)
          if [[ -s "slot-$component" ]]; then cat "slot-$component"; fi
          exit ;;
      esac
    done
    exit 1 ;;
  run:*)
    if [[ ${!#} == --version ]]; then
      [[ " $* " == *" --pull never --network none "* && ! -e fail-readiness-helper ]] || exit 1
      exit 0
    fi
    case "${!#}" in
      *:8080/*) [[ ! -e fail-gateway-readiness ]] || exit 1 ;;
    esac
    echo '{"status":"UP"}' ;;
  pull:*) touch unexpected-pull; exit 1 ;;
  *) exit 1 ;;
esac
STUB
for dependency in gateway registry; do
  cat > "production-probes/$dependency" <<'PROBE'
#!/usr/bin/env bash
set -euo pipefail
case "${0##*/}:$1" in
  gateway:service-registry) peer=api-gateway ;;
  registry:api-gateway) peer=service-registry ;;
  *) exit 1 ;;
esac
[[ -s "slot-$peer" && -s "dg-$peer" ]]
id=$(<"slot-$peer")
[[ ! -e "not-running-$id" ]]
if [[ $id == "$(printf '%064d' 12)" || $id == "$(printf '%064d' 22)" ]]; then
  version=v1.2.3
else
  version=unmanaged-observed
fi
jq -nc --arg digest "$(<"dg-$peer")" --arg version "$version" '{digest:$digest,kind:"local-image",status:"healthy",version:$version}'
PROBE
done
cat > production-probes/release-smoke <<'SMOKE'
#!/usr/bin/env bash
set -euo pipefail
[[ $1 == bootstrap && $# == 7 ]]
[[ ! -e "deployed/$2.json" ]]
[[ ! -e "fail-$2" ]]
jq -nc --arg phase "$1" --arg component "$2" --arg container "$3" --arg digest "$4" --arg scope "$7" '{status:"passed",phase:$phase,component:$component,container:$container,digest:$digest,scope:$scope}'
SMOKE
chmod 500 bin/{gh,docker} production-probes/*
reg=service-registry
gw=api-gateway
reg_digest=sha256:$(printf '%064d' 101)
gw_digest=sha256:$(printf '%064d' 102)
old_reg_digest=sha256:$(printf '%064d' 201)
old_gw_digest=sha256:$(printf '%064d' 202)
printf -v old_reg '%064d' 11
printf -v old_gw '%064d' 21
printf -v new_reg '%064d' 12
printf -v new_gw '%064d' 22
approval() {
  local component=$1 digest=$2 target=$3 peer=$4 peer_digest=$5 peer_version=$6 hash smoke
  hash=$(sha256sum < "production-probes/$peer")
  smoke=$(sha256sum < production-probes/release-smoke)
  jq -n --arg component "$component" --arg commit "$DEPLOY_TEST_SHA" --arg digest "$digest" \
    '{component:$component,commit:$commit,digest:$digest,image:("ghcr.io/isys3462-squad10hn/customer-"+$component),version:"v1.2.3"}' > manifest.json
  jq -n --arg commit "$DEPLOY_TEST_SHA" --arg digest "$digest" --arg target "$target" --arg tag "$component/v1.2.3" \
    --arg peer "$peer" --arg peerDigest "$peer_digest" --arg hash "${hash%% *}" --arg version "$peer_version" --arg smoke "${smoke%% *}" \
    --argjson expires "$(( $(date -u +%s) + 600 ))" \
    '{bootstrapPlan:"INFRA-01",bootstrapTarget:$target,commit:$commit,compatibility:"bootstrap",digest:$digest,expires:$expires,
      forwardEvidence:"FIXTURE",probes:{($peer):{digest:$peerDigest,kind:"local-image",sha256:$hash,version:$version}},
      review:"FIXTURE-REVIEW",role:"infra",smoke:{scope:"INFRA-FIXTURE",sha256:$smoke},tag:$tag}' > production-release.json
}
invoke() { bash "$deploy" manifest.json "$DEPLOY_TEST_SHA" "$1/v1.2.3" --bootstrap "$2" > result.log 2>&1; }
refuse() { if invoke "$1" "$2"; then echo "Unexpected bootstrap success"; exit 1; fi; grep -F -- "$3" result.log; }
approval "$reg" "$reg_digest" none gateway "$old_gw_digest" unmanaged-observed
refuse "$reg" none "dependency not proven healthy: gateway"
approval "$gw" "$gw_digest" none registry "$old_reg_digest" unmanaged-observed
refuse "$gw" none "dependency not proven healthy: registry"
[[ ! -e applied && ! -e stopped && ! -e "deployed/$reg.json" && ! -e "deployed/$gw.json" ]]
printf '%s\n' "$old_reg" > "slot-$reg"; printf '%s\n' "$reg" > "component-$old_reg"; printf '%s\n' "$old_reg_digest" > "dg-$reg"
printf '%s\n' "$old_gw" > "slot-$gw"; printf '%s\n' "$gw" > "component-$old_gw"; printf '%s\n' "$old_gw_digest" > "dg-$gw"
approval "$reg" "$reg_digest" "$old_reg" gateway "$gw_digest" unmanaged-observed
refuse "$reg" "$old_reg" "dependency health, image or version differs from approval: gateway"
[[ ! -e applied && ! -e "deployed/$reg.json" ]]
approval "$reg" "$reg_digest" "$old_reg" gateway "$old_gw_digest" unmanaged-observed
invoke "$reg" "$old_reg" || { cat result.log; exit 1; }
[[ $(<"slot-$reg") == "$new_reg" && $(<"slot-$gw") == "$old_gw" ]]
jq -e --arg d "$reg_digest" '.digest==$d and .component=="service-registry"' "deployed/$reg.json" >/dev/null
approval "$gw" "$gw_digest" "$old_gw" registry "$reg_digest" v1.2.3
touch fail-api-gateway
refuse "$gw" "$old_gw" "Stopped the identified new component only"
[[ $(<stopped) == "$new_gw" && $(<"slot-$reg") == "$new_reg" && ! -e "deployed/$gw.json" ]]
[[ $(grep -c '^api-gateway$' applied) == 1 ]]
grep -Fq "refs/tags/service-registry/v1.2.3" attestation-calls
grep -Fq "refs/tags/api-gateway/v1.2.3" attestation-calls
printf '%s\n' 'Passed: cold slot refused in either order; peer mismatch refused; Registry-first warm rollout and targeted failed-Gateway cleanup verified.'

# Verify the candidate cold pair through its real entry point.
rm -f "deployed/$reg.json" "slot-$reg" "slot-$gw" "dg-$reg" "dg-$gw" stopped applied fail-api-gateway
pair_deploy="$(dirname -- "$deploy")/bootstrap-infra.sh"
cat > production-probes/infra-bootstrap-smoke <<'PAIR_SMOKE'
#!/usr/bin/env bash
set -euo pipefail
[[ $# == 6 && "$1" =~ ^[0-9a-f]{40}$ && "$6" == INFRA-FIXTURE ]]
[[ ! -e deployed/infra-first-pair.json && ! -e deployed/api-gateway.json && ! -e deployed/service-registry.json ]]
[[ ! ${REGISTRY_PASSWORD+x} && ! ${GH_TOKEN+x} && ! -e fail-pair-smoke ]]
[[ $(<slot-service-registry) == "$2" && $(<dg-service-registry) == "$3" ]]
[[ $(<slot-api-gateway) == "$4" && $(<dg-api-gateway) == "$5" ]]
jq -nc --arg scope "$6" --arg r "$2" --arg rd "$3" --arg g "$4" --arg gd "$5" \
  '{scope:$scope,registry:$r,registryDigest:$rd,gateway:$g,gatewayDigest:$gd,status:"passed"}'
PAIR_SMOKE
chmod 500 production-probes/infra-bootstrap-smoke
approval "$reg" "$reg_digest" none gateway "$gw_digest" v1.2.3
cp manifest.json registry.json
approval "$gw" "$gw_digest" none registry "$reg_digest" v1.2.3
cp manifest.json gateway.json
smoke_sha=$(sha256sum < production-probes/infra-bootstrap-smoke)
jq -n --slurpfile registry registry.json --slurpfile gateway gateway.json \
  --arg h "$(printf '%064d' 9)" --arg smoke "${smoke_sha%% *}" --argjson expires "$(( $(date -u +%s) + 600 ))" '
  {schema:1,role:"infra",scope:"INFRA-FIXTURE",review:"FIXTURE-PAIR-REVIEW",expires:$expires,
   release:{serviceRegistry:$registry[0],apiGateway:$gateway[0]},
   smokeSha256:$smoke,targets:{"service-registry":{id:"none",composeHash:$h},"api-gateway":{id:"none",composeHash:$h}}}' > pair-approval.json
run_pair() { bash "$pair_deploy" registry.json gateway.json "$DEPLOY_TEST_SHA" pair-approval.json > cold.log 2>&1; }
fail_pair() { if run_pair; then echo 'Unsafe cold bootstrap succeeded'; exit 1; fi; grep -F -- "$1" cold.log; }
cp pair-approval.json pair-approval-good.json
touch missing-readiness-helper
fail_pair 'Pinned readiness image is not staged'
[[ ! -e applied && ! -e unexpected-pull && ! -e deployed/infra-first-pair.json ]]
rm missing-readiness-helper
touch fail-readiness-helper
fail_pair 'Pinned readiness image cannot run offline'
[[ ! -e applied && ! -e unexpected-pull && ! -e deployed/infra-first-pair.json ]]
rm fail-readiness-helper
jq '.targets["api-gateway"].composeHash = ("1"*64)' pair-approval-good.json > pair-approval.json
fail_pair 'Pinned Compose configuration differs'
[[ ! -e applied ]]
cp pair-approval-good.json pair-approval.json
touch fail-gateway-readiness
fail_pair 'Cold pair failed'
diff -u <(printf '%s\n' "$reg" "$gw") applied
diff -u <(printf '%s\n' "$new_gw" "$new_reg") stopped
[[ ! -e deployed/infra-first-pair.json ]]
rm -f fail-gateway-readiness applied stopped "slot-$reg" "slot-$gw" "not-running-$new_reg" "not-running-$new_gw"
touch fail-pair-smoke
fail_pair 'Cold pair failed'
diff -u <(printf '%s\n' "$new_gw" "$new_reg") stopped
[[ ! -e deployed/infra-first-pair.json ]]
rm -f fail-pair-smoke applied stopped "slot-$reg" "slot-$gw" "not-running-$new_reg" "not-running-$new_gw"
run_pair || { cat cold.log; exit 1; }
diff -u <(printf '%s\n' "$reg" "$gw") applied
jq -e --arg r "$reg_digest" --arg g "$gw_digest" '.release.serviceRegistry.digest==$r and .release.apiGateway.digest==$g and .smoke.status=="passed"' deployed/infra-first-pair.json >/dev/null
[[ ! -e stopped && ! -e "deployed/$reg.json" && ! -e "deployed/$gw.json" ]]
fail_pair 'A managed Infra baseline is already recorded'
approval "$gw" "$gw_digest" "$new_gw" registry "$reg_digest" v1.2.3
refuse "$gw" "$new_gw" 'An official release is already recorded; bootstrap refused'
printf '%s\n' 'Cold pair gates hit: exact-target refusal, ordered recovery, bounded smoke and one atomic managed baseline.'
