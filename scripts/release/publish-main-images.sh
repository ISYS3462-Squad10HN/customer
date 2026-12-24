#!/usr/bin/env bash
# Push the images that this main run built and scanned. Keeps each registry manifest for Testing.
set -euo pipefail
shopt -s nullglob
sha=${GITHUB_SHA:?} registry=${IMAGE_PREFIX:?}
fixture_label=io.roomscanner.fixture
mkdir registry-manifests

for archive in ci-images/*.tar.gz; do
  component=$(basename "$archive" .tar.gz)
  sha256sum --check "ci-images/$component.sha256"
  docker load --input "$archive"
  source="roomscanner/$component:ci-$sha"
  label() { docker image inspect --format "{{ index .Config.Labels \"$1\" }}" "$source"; }
  [[ $(label org.opencontainers.image.revision) == "$sha" ]]
  if [[ -n $(label "$fixture_label") ]]; then
    echo "$component is a fixture build for Testing only, so it is not published."
    continue
  fi
  image="$registry-$component"
  docker tag "$source" "$image:git-$sha"
  push_log=$(docker push "$image:git-$sha")
  digest=$(sed -nE 's/.*digest: (sha256:[a-f0-9]{64}) size: .*/\1/p' <<< "$push_log")
  [[ "$digest" =~ ^sha256:[a-f0-9]{64}$ ]]
  manifest="registry-manifests/$component.json"
  docker buildx imagetools inspect --raw "$image@$digest" > "$manifest"
  # An image index has no config, so Testing could not match it to the image it ran.
  jq -e '.config.digest | test("^sha256:[a-f0-9]{64}$")' "$manifest" > /dev/null
  echo "${digest#sha256:}  $manifest" | sha256sum --check
  echo "${digest#sha256:}  $image" >> published-images.txt
done

if [[ -s published-images.txt ]]; then echo 'published=true' >> "$GITHUB_OUTPUT"; fi
