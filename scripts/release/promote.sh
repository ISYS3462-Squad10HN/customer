#!/usr/bin/env bash
# Release the image that main already built for this commit. Nothing here builds an image.
set -euo pipefail
sha=${GITHUB_SHA:?} image=${IMAGE_REPO:?} component=${COMPONENT:?} version=${VERSION:?}
repo=ISYS3462-Squad10HN/customer

digest_of() { docker buildx imagetools inspect "$1" --format '{{ json .Manifest }}' | jq -r .digest; }

# Prints nothing when the tag does not exist. Any other registry failure stops the release.
existing_digest() {
  local digest
  if digest=$(digest_of "$1" 2> inspect-error.log); then
    echo "$digest"
  elif ! grep -Fq "$1: not found" inspect-error.log; then
    echo "::error::Could not read $1 from the registry. Try again when it answers." >&2
    cat inspect-error.log >&2
    return 1
  fi
}

find_image() {
  local digest
  digest=$(existing_digest "$image:git-$sha")
  if [[ -z "$digest" ]]; then
    echo "::error::Main published no $component image for $sha. Tag the commit whose main run last built $component. A fixture build is never published."
    exit 1
  fi
  [[ "$digest" =~ ^sha256:[a-f0-9]{64}$ ]]
  gh attestation verify "oci://$image@$digest" --repo "$repo" \
    --signer-workflow "$repo/.github/workflows/main-validation.yml" \
    --deny-self-hosted-runners --source-digest "$sha" --source-ref refs/heads/main
  # Scan again, because new vulnerabilities may be known since main built the image.
  docker pull "$image@$digest"
  mkdir -p ci-images
  docker save "$image@$digest" | gzip -1 > "ci-images/$component.tar.gz"
  sha256sum "ci-images/$component.tar.gz" > "ci-images/$component.sha256"
  echo "digest=$digest" >> "$GITHUB_OUTPUT"
}

tag_image() {
  local digest=${DIGEST:?} tag="$image:$version" existing
  existing=$(existing_digest "$tag")
  if [[ -n "$existing" && "$existing" != "$digest" ]]; then
    echo "::error::$tag already names another image. Release a new version instead."
    exit 1
  fi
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
