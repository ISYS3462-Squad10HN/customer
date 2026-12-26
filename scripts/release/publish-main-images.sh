#!/usr/bin/env bash
# Push the images that this main run built and scanned. Keeps each registry manifest for Testing.
# One commit has one image per component. A re-run reuses it, or stops before it pushes anything.
set -euo pipefail
shopt -s nullglob
source "$(dirname -- "${BASH_SOURCE[0]}")/registry.sh"
sha=${GITHUB_SHA:?} registry=${IMAGE_PREFIX:?}
fixture_label=io.roomscanner.fixture
declare -A published=()
mkdir registry-manifests

save_manifest() { # component, digest
  docker buildx imagetools inspect --raw "$registry-$1@$2" > "registry-manifests/$1.json"
  echo "${2#sha256:}  registry-manifests/$1.json" | sha256sum --check
}

# The image config ID stays the same however an archive or a layer is compressed. The registry digest may not.
same_config() { # component
  local archived
  archived=$(tar -xOzf "ci-images/$1.tar.gz" manifest.json | jq -er '.[0].Config' | sed 's#.*/##; s#\.json$##')
  jq -e --arg id "sha256:$archived" '.config.digest == $id' "registry-manifests/$1.json" > /dev/null
}

for archive in ci-images/*.tar.gz; do
  component=$(basename "$archive" .tar.gz)
  sha256sum --check "ci-images/$component.sha256"
  docker load --input "$archive"
  source="roomscanner/$component:ci-$sha"
  label() { docker image inspect --format "{{ index .Config.Labels \"$1\" }}" "$source"; }
  revision=$(label org.opencontainers.image.revision)
  if [[ "$revision" != "$sha" ]]; then
    echo "::error::The $component image was built from another commit."
    exit 1
  fi
  fixture=$(label "$fixture_label")
  if [[ -n "$fixture" ]]; then
    echo "$component is a fixture build for Testing only, so it is not published."
    continue
  fi
  digest=$(existing_digest "$registry-$component:git-$sha")
  if [[ -n "$digest" ]]; then
    save_manifest "$component" "$digest"
    if ! same_config "$component"; then
      echo "::error::$sha already has another $component image. Merge a new commit to get a new image."
      exit 1
    fi
    echo "$component is already published for this commit, so its image is reused."
  fi
  published[$component]=$digest
done

for component in "${!published[@]}"; do
  digest=${published[$component]}
  tag="$registry-$component:git-$sha"
  if [[ -z "$digest" ]]; then
    docker tag "roomscanner/$component:ci-$sha" "$tag"
    push_log=$(docker push "$tag")
    digest=$(sed -nE 's/.*digest: (sha256:[a-f0-9]{64}) size: .*/\1/p' <<< "$push_log")
    [[ "$digest" =~ ^sha256:[a-f0-9]{64}$ ]]
    save_manifest "$component" "$digest"
    # An image index has no config, so Testing could not match it to the image it ran.
    same_config "$component"
    if [[ $(digest_of "$tag") != "$digest" ]]; then
      echo "::error::Another run published $component for $sha at the same time. Run the failed job again."
      exit 1
    fi
  fi
  echo "${digest#sha256:}  $registry-$component" >> published-images.txt
done

if [[ -s published-images.txt ]]; then echo 'published=true' >> "$GITHUB_OUTPUT"; fi
