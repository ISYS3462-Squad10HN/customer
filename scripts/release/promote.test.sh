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
mkdir bin ci-images acceptance
pids=()
cat > bin/gh <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$@" > "$GH_ARGS"
(( GH_RESULT == 0 )) || { echo 'signature refused' >&2; exit "$GH_RESULT"; }
printf '[{"verificationResult":{"signature":{"certificate":{"runInvocationURI":"%s"}}}}]\n' "$GH_RUN"
STUB
chmod +x bin/gh
export PATH="$work/bin:$PATH" GH_RUN=https://github.com/ISYS3462-Squad10HN/customer/actions/runs/70/attempts/1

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

start_run() { # Forget the files of the previous main run. The registry keeps its images.
  rm -rf ci-images registry-manifests published-images.txt
  mkdir ci-images
  : > "$GITHUB_OUTPUT"
}

# A complete re-run can give the same image in a differently packed archive, or a different image.
gzip -dc ci-images/web.tar.gz | gzip -9 > repacked.tar.gz
first_manifest=$(sha256sum < registry-manifests/web.json)
start_run
mv repacked.tar.gz ci-images/web.tar.gz
sha256sum ci-images/web.tar.gz > ci-images/web.sha256
bash "$scripts/publish-main-images.sh" > publish.log
grep -Fq 'already published' publish.log
[[ $(sha256sum < registry-manifests/web.json) == "$first_manifest" ]]
[[ $(cat published-images.txt) == "${digest#sha256:}  $IMAGE_PREFIX-web" ]]
start_run
archive api-gateway 'first build'
archive web 'second build'
refused 'already has another web image' bash "$scripts/publish-main-images.sh"
[[ $(digest_of "$IMAGE_PREFIX-web:git-$GITHUB_SHA") == "$digest" ]]
if digest_of "$IMAGE_PREFIX-api-gateway:git-$GITHUB_SHA" > /dev/null 2>&1; then
  echo 'A refused run must not publish its other images.' >&2
  exit 1
fi
[[ ! -s published-images.txt && ! -s "$GITHUB_OUTPUT" ]]
echo 'Publishing again reuses the same image and refuses another one before it pushes anything.'

start_run
archive web 'first build'
echo broken >> ci-images/web.tar.gz
refused 'FAILED' bash "$scripts/publish-main-images.sh"
start_run
archive identity-service 'wrong commit' --label org.opencontainers.image.revision=another
refused 'built from another commit' bash "$scripts/publish-main-images.sh"
echo 'A damaged archive and an image of another commit are refused.'

start_run
archive review-service 'concurrent retry'
for attempt in one two; do
  mkdir "$attempt"
  cp -R ci-images "$attempt"
  (cd "$attempt" && GITHUB_OUTPUT="$PWD/output" bash "$scripts/publish-main-images.sh" > publish.log 2>&1) &
  pids+=("$!")
done
for pid in "${pids[@]}"; do wait "$pid"; done
cmp one/published-images.txt two/published-images.txt
echo 'Two attempts at the same time publish one image.'

openssl genrsa -out testing.key 2048 2> /dev/null
openssl rsa -in testing.key -pubout -out testing.pub 2> /dev/null
openssl genrsa -out other.key 2048 2> /dev/null
export IMAGE_REPO="$IMAGE_PREFIX-web" COMPONENT=web VERSION=v1.0.0 ACCEPTANCE_KEY="$work/testing.pub"
record="acceptance/testing-acceptance-web-$GITHUB_SHA.json"
in_days() { date -u -d "@$(($(date +%s) + $1 * 86400))" +%Y-%m-%dT%H:%M:%SZ; }
accept() { # jq change to a valid record, signing key
  jq -n --arg sha "$GITHUB_SHA" --arg image "$IMAGE_REPO" --arg digest "$digest" --arg config "sha256:$config" \
    --arg from "$(in_days -1)" --arg to "$(in_days 13)" '{
      schema: 1, target: "roomscanner-main-testing", repository: "https://github.com/ISYS3462-Squad10HN/customer",
      component: "web", source_revision: $sha, image: $image, registry_digest: $digest, image_config_id: $config,
      testing_revision: "3333333333333333333333333333333333333333", build_run: {id: 70, attempt: 1},
      accepted_at: $from, expires_at: $to}' | jq "${1:-.}" > "$record"
  openssl dgst -sha256 -sign "${2:-testing.key}" -out "$record.sig" "$record"
}
find_refused() { # expected message, then what accept takes
  local expected=$1
  shift
  accept "$@"
  refused "$expected" bash "$scripts/promote.sh" find
}

refused 'has no Testing acceptance' bash "$scripts/promote.sh" find
accept
rm "$record.sig"
refused 'has no Testing acceptance' bash "$scripts/promote.sh" find
accept
ACCEPTANCE_KEY="$work/missing.pub" refused 'No Testing acceptance key' bash "$scripts/promote.sh" find
sed -i 's/"attempt": 1/"attempt": 2/' "$record"
refused 'signature is not valid' bash "$scripts/promote.sh" find
find_refused 'signature is not valid' . other.key
for change in '.schema = 2' '.target = "another-stack"' '.repository = "https://github.com/other/customer"' \
  '.component = "api-gateway"' '.source_revision = "2222222222222222222222222222222222222222"' \
  '.image = "ghcr.io/other/customer-web"' '.registry_digest = "latest"' 'del(.image_config_id)' \
  '.testing_revision = null' '.build_run.attempt = 0' '.note = "extra"' '[.]'; do
  find_refused 'does not describe this release' "$change"
done
for change in ".expires_at = \"$(in_days 0)\"" ".accepted_at = \"$(in_days 1)\"" ".expires_at = \"$(in_days 14)\"" \
  '.expires_at = "tomorrow"'; do
  find_refused 'is not valid now' "$change"
done
missing="sha256:$(printf '%064d' 9)"
find_refused 'is not in the registry' ".registry_digest = \"$missing\""
find_refused 'another image config' ".image_config_id = \"$missing\""
find_refused 'another main run' '.build_run.id = 71'
GH_RUN=${GH_RUN%1}2 find_refused 'another main run'
GH_RESULT=1 find_refused 'signature refused'
[[ ! -s "$GITHUB_OUTPUT" ]]
echo 'A missing, unsigned, changed, expired or mismatched Testing acceptance is refused.'

start_run
accept '.build_run.attempt = 2' # The publish job of attempt 1 stays valid when another job runs again.
bash "$scripts/promote.sh" find > find.log
accept
bash "$scripts/promote.sh" find > find.log
grep -Fxq "digest=$digest" "$GITHUB_OUTPUT"
sha256sum --check --quiet ci-images/web.sha256
diff -u <(printf '%s\n' attestation verify "oci://$IMAGE_REPO@$digest" --repo ISYS3462-Squad10HN/customer \
  --signer-workflow ISYS3462-Squad10HN/customer/.github/workflows/main-validation.yml \
  --deny-self-hosted-runners --source-digest "$GITHUB_SHA" --source-ref refs/heads/main --format json) "$GH_ARGS"
DIGEST="$digest" bash "$scripts/promote.sh" tag > tag.log 2>&1
[[ $(digest_of "$IMAGE_REPO:v1.0.0") == "$digest" ]]
jq -e --arg image "$IMAGE_REPO" --arg digest "$digest" --arg commit "$GITHUB_SHA" \
  '. == {component: "web", version: "v1.0.0", commit: $commit, image: $image, digest: $digest}' component-release.json > /dev/null
bash "$scripts/promote.sh" find > find.log
DIGEST="$digest" bash "$scripts/promote.sh" tag > tag.log 2>&1
echo 'A release adds its version tag to the accepted digest, and running it again is safe.'

# Push another image under the commit tag, as someone with registry access could.
archive web 'pushed by hand' --label io.roomscanner.fixture=true
docker tag "roomscanner/web:ci-$GITHUB_SHA" "$IMAGE_REPO:git-$GITHUB_SHA"
docker push --quiet "$IMAGE_REPO:git-$GITHUB_SHA" > /dev/null
other=$(digest_of "$IMAGE_REPO:git-$GITHUB_SHA")
other_config=$(docker buildx imagetools inspect --raw "$IMAGE_REPO@$other" | jq -r .config.digest)
[[ "$other" != "$digest" ]]
: > "$GITHUB_OUTPUT"
VERSION=v1.0.1 bash "$scripts/promote.sh" find > find.log
grep -Fxq "digest=$digest" "$GITHUB_OUTPUT"
VERSION=v1.0.1 find_refused 'is a fixture build' ".registry_digest = \"$other\" | .image_config_id = \"$other_config\""
DIGEST="$other" refused 'already names another image' bash "$scripts/promote.sh" tag
archive web 'pushed by hand' --label org.opencontainers.image.revision=another
docker tag "roomscanner/web:ci-$GITHUB_SHA" "$IMAGE_REPO:by-hand"
docker push --quiet "$IMAGE_REPO:by-hand" > /dev/null
unrelated=$(digest_of "$IMAGE_REPO:by-hand")
unrelated_config=$(docker buildx imagetools inspect --raw "$IMAGE_REPO@$unrelated" | jq -r .config.digest)
VERSION=v1.0.1 find_refused 'built from another commit' \
  ".registry_digest = \"$unrelated\" | .image_config_id = \"$unrelated_config\""
docker buildx imagetools create --prefer-index=false --tag "$IMAGE_REPO:v1.0.2" "$IMAGE_REPO@$other" 2> /dev/null
accept
VERSION=v1.0.2 refused 'already names another image' bash "$scripts/promote.sh" find
[[ $(digest_of "$IMAGE_REPO:v1.0.0") == "$digest" ]]
IMAGE_REPO=127.0.0.1:1/customer-web DIGEST="$digest" refused 'Could not read' bash "$scripts/promote.sh" tag
start_run
archive web 'first build'
IMAGE_PREFIX=127.0.0.1:1/customer refused 'Could not read' bash "$scripts/publish-main-images.sh"
echo 'A moved commit tag changes nothing. A fixture, a taken version and an unreachable registry are refused.'

start_run
archive discovery-service 'synthetic catalogue' --label io.roomscanner.fixture=true
bash "$scripts/publish-main-images.sh" > publish.log
[[ ! -s "$GITHUB_OUTPUT" ]]
echo 'A main run with only a fixture build publishes nothing.'
