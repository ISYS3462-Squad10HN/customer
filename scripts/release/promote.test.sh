#!/usr/bin/env bash
# Publish from main, then release, against a temporary local registry. Only the gh signature check is a stub.
set -euo pipefail
scripts=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d)
registry=$(docker run --detach --rm --publish 127.0.0.1::5000 \
  registry:3.0.0@sha256:6c5666b861f3505b116bb9aa9b25175e71210414bd010d92035ff64018f9457e)
trap 'docker rm --force "$registry" > /dev/null; rm -rf -- "$work"' EXIT
cd "$work"
address="127.0.0.1:$(docker port "$registry" 5000/tcp | sed -n '1s/.*://p')"
for _ in {1..30}; do curl --fail --silent "http://$address/v2/" > /dev/null && break; sleep 1; done

export GITHUB_SHA=1111111111111111111111111111111111111111 GITHUB_OUTPUT="$work/output"
export IMAGE_PREFIX="$address/customer" GH_ARGS="$work/gh-args" GH_RESULT=0 BUILDX_NO_DEFAULT_ATTESTATIONS=1
mkdir bin ci-images
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$GH_ARGS"
(( GH_RESULT == 0 )) || { echo 'signature refused' >&2; exit "$GH_RESULT"; }
STUB
chmod +x bin/gh
export PATH="$work/bin:$PATH"

archive() { # component, content, optional build arguments
  printf 'FROM scratch\nCOPY payload /payload\n' > Dockerfile
  printf '%s\n' "$2" > payload
  docker build --quiet --label "org.opencontainers.image.revision=$GITHUB_SHA" "${@:3}" \
    --tag "roomscanner/$1:ci-$GITHUB_SHA" . > /dev/null
  docker save "roomscanner/$1:ci-$GITHUB_SHA" | gzip -1 > "ci-images/$1.tar.gz"
  sha256sum "ci-images/$1.tar.gz" > "ci-images/$1.sha256"
}
digest_of() { docker buildx imagetools inspect "$1" --format '{{ json .Manifest }}' | jq -r .digest; }
refused() { # expected message, then the command
  local expected=$1
  shift
  if "$@" > refused.log 2>&1; then echo "Expected a refusal: $*" >&2; exit 1; fi
  grep -Fq "$expected" refused.log || { cat refused.log >&2; exit 1; }
}

archive web 'first build'
archive discovery-service 'synthetic catalogue' --label io.roomscanner.fixture=true
bash "$scripts/publish-main-images.sh" > publish.log
grep -Fxq 'published=true' "$GITHUB_OUTPUT"
[[ $(ls registry-manifests) == web.json ]]
digest="sha256:$(sha256sum < registry-manifests/web.json | cut -d' ' -f1)"
[[ $(cat published-images.txt) == "${digest#sha256:}  $IMAGE_PREFIX-web" ]]
# Testing knows the image by the config inside the archive, so the registry copy must carry the same one.
config=$(tar -xOzf ci-images/web.tar.gz manifest.json | jq -r '.[0].Config' | sed 's#.*/##; s#\.json$##')
jq -e --arg config "sha256:$config" '.config.digest == $config' registry-manifests/web.json > /dev/null
echo 'Main publishes the scanned image and never the fixture build.'

export IMAGE_REPO="$IMAGE_PREFIX-web" COMPONENT=web VERSION=v1.0.0
GH_RESULT=1 refused 'signature refused' bash "$scripts/promote.sh" find
rm -rf ci-images
: > "$GITHUB_OUTPUT"
bash "$scripts/promote.sh" find > find.log
grep -Fxq "digest=$digest" "$GITHUB_OUTPUT"
sha256sum --check --quiet ci-images/web.sha256
diff -u <(printf '%s\n' attestation verify "oci://$IMAGE_REPO@$digest" --repo ISYS3462-Squad10HN/customer \
  --signer-workflow ISYS3462-Squad10HN/customer/.github/workflows/main-validation.yml \
  --deny-self-hosted-runners --source-digest "$GITHUB_SHA" --source-ref refs/heads/main) "$GH_ARGS"
DIGEST="$digest" bash "$scripts/promote.sh" tag > tag.log 2>&1
[[ $(digest_of "$IMAGE_REPO:v1.0.0") == "$digest" ]]
jq -e --arg image "$IMAGE_REPO" --arg digest "$digest" --arg commit "$GITHUB_SHA" \
  '. == {component: "web", version: "v1.0.0", commit: $commit, image: $image, digest: $digest}' component-release.json > /dev/null
DIGEST="$digest" bash "$scripts/promote.sh" tag > tag.log 2>&1
echo 'A release adds its version tag to the same digest, and running it again is safe.'

COMPONENT=discovery-service IMAGE_REPO="$IMAGE_PREFIX-discovery-service" \
  refused 'Main published no discovery-service image' bash "$scripts/promote.sh" find
GITHUB_SHA=2222222222222222222222222222222222222222 \
  refused 'Main published no web image' bash "$scripts/promote.sh" find
rm -rf ci-images registry-manifests published-images.txt
mkdir ci-images
archive web 'second build'
bash "$scripts/publish-main-images.sh" > publish.log
second=$(digest_of "$IMAGE_REPO:git-$GITHUB_SHA")
[[ "$second" != "$digest" ]]
DIGEST="$second" refused 'already names another image' bash "$scripts/promote.sh" tag
[[ $(digest_of "$IMAGE_REPO:v1.0.0") == "$digest" ]]
for step in find tag; do
  IMAGE_REPO=127.0.0.1:1/customer-web DIGEST="$digest" refused 'Could not read' bash "$scripts/promote.sh" "$step"
done
echo 'A missing image, a fixture build, a moved version tag and an unreachable registry are refused.'

rm -rf ci-images registry-manifests published-images.txt
mkdir ci-images
: > "$GITHUB_OUTPUT"
archive discovery-service 'synthetic catalogue' --label io.roomscanner.fixture=true
bash "$scripts/publish-main-images.sh" > publish.log
[[ ! -s "$GITHUB_OUTPUT" ]]
echo 'A main run with only a fixture build publishes nothing.'
