#!/usr/bin/env bash
# Release the exact image that Testing accepted. Nothing here builds an image or looks one up by a tag.
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/registry.sh"
sha=${GITHUB_SHA:?} image=${IMAGE_REPO:?} component=${COMPONENT:?} version=${VERSION:?}
repo=ISYS3462-Squad10HN/customer
record="acceptance/testing-acceptance-$component-$sha.json"

refuse() { echo "::error::$1" >&2; exit 1; }

check_acceptance() {
  local key=${ACCEPTANCE_KEY:?}
  [[ -f "$record" && -f "$record.sig" ]] ||
    refuse "$component $version has no Testing acceptance for $sha. Attach ${record##*/} and its .sig file to the release, then run the failed jobs again."
  [[ -f "$key" ]] || refuse "No Testing acceptance key is on main, so no image can be released yet."
  openssl dgst -sha256 -verify "$key" -signature "$record.sig" "$record" > /dev/null 2>&1 ||
    refuse "The Testing acceptance signature is not valid."
  jq -es --arg repository "https://github.com/$repo" --arg component "$component" --arg sha "$sha" --arg image "$image" '
    def digest: type == "string" and test("^sha256:[a-f0-9]{64}$");
    def id: type == "number" and . > 0 and floor == .;
    length == 1 and (.[0] | type == "object" and
      keys == ["accepted_at", "build_run", "component", "expires_at", "image", "image_config_id", "registry_digest",
               "repository", "schema", "source_revision", "target", "testing_revision"] and
      .schema == 1 and .target == "roomscanner-main-testing" and .repository == $repository and
      .component == $component and .source_revision == $sha and .image == $image and
      (.registry_digest | digest) and (.image_config_id | digest) and
      (.testing_revision | type == "string" and test("^[a-f0-9]{40}$")) and
      (.build_run | type == "object" and keys == ["attempt", "id"] and all(.[]; id)))' "$record" > /dev/null ||
    refuse "The Testing acceptance does not describe this release of $component."
  jq -e '(.accepted_at | fromdateiso8601) as $from | (.expires_at | fromdateiso8601) as $to |
    $from <= now and now < $to and $to - $from <= 14 * 86400' "$record" > /dev/null 2>&1 ||
    refuse "The Testing acceptance is not valid now. Let Testing accept a new image, then release that commit."
}

check_version_tag() { # digest
  local existing
  existing=$(existing_digest "$image:$version")
  [[ -z "$existing" || "$existing" == "$1" ]] ||
    refuse "$image:$version already names another image. Release a new version instead."
}

# The publish job of an earlier attempt stays valid when only other jobs ran again.
check_main_attestation() { # digest
  gh attestation verify "oci://$image@$1" --repo "$repo" \
    --signer-workflow "$repo/.github/workflows/main-validation.yml" \
    --deny-self-hosted-runners --source-digest "$sha" --source-ref refs/heads/main --format json > attestation.json
  jq -e --arg repo "$repo" --slurpfile accepted "$record" '$accepted[0].build_run as $run |
    any(.[].verificationResult.signature.certificate.runInvocationURI;
      capture("^https://github.com/\($repo)/actions/runs/(?<id>[0-9]+)/attempts/(?<attempt>[0-9]+)$") |
      (.id | tonumber) == $run.id and (.attempt | tonumber) <= $run.attempt)' attestation.json > /dev/null ||
    refuse "This image comes from another main run than the one that Testing accepted."
}

find_image() {
  local digest fixture
  check_acceptance
  digest=$(jq -r .registry_digest "$record")
  docker buildx imagetools inspect --raw "$image@$digest" > registry-manifest.json ||
    refuse "The image that Testing accepted is not in the registry, or the registry does not answer."
  [[ $(jq -r .config.digest registry-manifest.json) == $(jq -r .image_config_id "$record") ]] ||
    refuse "The registry digest has another image config than the one that Testing ran."
  check_main_attestation "$digest"
  check_version_tag "$digest"
  docker pull "$image@$digest"
  label() { docker image inspect --format "{{ index .Config.Labels \"$1\" }}" "$image@$digest"; }
  fixture=$(label io.roomscanner.fixture)
  [[ -z "$fixture" ]] || refuse "This image is a fixture build, so it can never be released."
  [[ $(label org.opencontainers.image.revision) == "$sha" ]] || refuse "This image was built from another commit."
  # The workflow scans it again, because new vulnerabilities may be known since main built the image.
  mkdir -p ci-images
  docker save "$image@$digest" | gzip -1 > "ci-images/$component.tar.gz"
  sha256sum "ci-images/$component.tar.gz" > "ci-images/$component.sha256"
  echo "digest=$digest" >> "$GITHUB_OUTPUT"
}

tag_image() {
  local digest=${DIGEST:?} tag="$image:$version"
  check_version_tag "$digest"
  # Without this flag, buildx wraps a single image in an index and the digest changes.
  docker buildx imagetools create --prefer-index=false --tag "$tag" "$image@$digest"
  [[ $(digest_of "$tag") == "$digest" ]]
  jq -n --arg component "$component" --arg version "$version" --arg commit "$sha" \
    --arg image "$image" --arg digest "$digest" \
    '{component: $component, version: $version, commit: $commit, image: $image, digest: $digest}' > component-release.json
}

case ${1:-} in
  find) find_image ;;
  tag) tag_image ;;
  *) echo 'Usage: promote.sh find|tag' >&2; exit 2 ;;
esac
