#!/usr/bin/env bash
# Both deployment entry points validate the component, tag and image before calling this helper.
set -euo pipefail
image=$1 digest=$2 sha=$3 tag=$4
repo=ISYS3462-Squad10HN/customer
common=(--repo "$repo" --deny-self-hosted-runners --source-digest "$sha")
signed_by_release=("${common[@]}" --signer-workflow "$repo/.github/workflows/release.yml" --source-ref "refs/tags/$tag")
signed_by_main=("${common[@]}" --signer-workflow "$repo/.github/workflows/main-validation.yml" --source-ref refs/heads/main)
# The listed images came out before main published any, so their release run built them. Nothing else is exempt:
# a new tag on an old commit, or a re-run of an old release, still builds an image that Testing never ran.
built_by_release() { grep -Fxq -- "$tag $digest" "$(dirname -- "${BASH_SOURCE[0]}")/built-by-release.txt"; }
root=${ROOMSCANNER_DEPLOY_ROOT:?}
trust="$root/production-trust"
if [[ ! -e "$trust" && ! -L "$trust" ]]; then
  gh attestation verify "oci://$image@$digest" "${signed_by_release[@]}"
  built_by_release || gh attestation verify "oci://$image@$digest" "${signed_by_main[@]}"
  exit
fi

# The trust root is provisioned independently and must never come from a release archive.
sealed() {
  [[ -O "$1" && ! -L "$1" && $(stat -c %a -- "$1") == "$2" ]]
}
[[ "$digest" =~ ^sha256:[a-f0-9]{64}$ ]]
evidence="$root/production-evidence"
roots="$trust/roots.jsonl"
manifest="$evidence/${digest#sha256:}.manifest"
bundle="$evidence/${digest#sha256:}.jsonl"
for dir in "$root" "$trust" "$evidence"; do
  [[ -d "$dir" ]] && sealed "$dir" 700 || exit 1
done
for file in "$roots" "$manifest" "$bundle"; do
  [[ -f "$file" ]] && sealed "$file" 600 || exit 1
  (( $(stat -c %s -- "$file") <= 4194304 ))
done
actual=$(sha256sum < "$manifest")
[[ "${actual%% *}" == "${digest#sha256:}" ]]
verify_offline() {
  gh attestation verify "$manifest" --bundle "$bundle" --custom-trusted-root "$roots" "$@" --format json |
    jq -e --arg image "$image" --arg hash "${digest#sha256:}" '
      any(.[].verificationResult.statement.subject[];
          .name == $image and .digest.sha256 == $hash)' >/dev/null
}
verify_offline "${signed_by_release[@]}"
built_by_release || verify_offline "${signed_by_main[@]}"
