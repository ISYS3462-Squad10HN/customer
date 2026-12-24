#!/usr/bin/env bash
set -euo pipefail

repo_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)
if [[ -n "${MSYSTEM:-}" ]]; then
  export MSYS_NO_PATHCONV=1
  export TMPDIR
  TMPDIR=$(cygpath -m "${TEMP:?}")
fi
scratch=$(mktemp -d)
suffix=$$
clean_image="roomscanner/image-secret-check:clean-$suffix"
sentinel_image="roomscanner/image-secret-check:sentinel-$suffix"
sentinel_access_id=$(printf 'AKIA%04X%04X%04X%04X' "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM")
scanner_image=$(sed -n 's/^scanner=//p' "$repo_root/scripts/ci/check-image-secrets.sh")

cleanup() {
  docker image rm --force "$clean_image" "$sentinel_image" >/dev/null 2>&1 || true
  rm -rf -- "$scratch"
}
trap cleanup EXIT

cat > "$scratch/clean.Dockerfile" <<'DOCKERFILE'
FROM scratch
DOCKERFILE
cat > "$scratch/sentinel.Dockerfile" <<DOCKERFILE
FROM scratch
ENV AWS_ACCESS_KEY_ID=$sentinel_access_id
COPY sentinel.env /run/example-credentials
DOCKERFILE
printf 'AWS_ACCESS_KEY_ID=%s\n' "$sentinel_access_id" > "$scratch/sentinel.env"

docker build --pull=false --network none --quiet --tag "$clean_image" --file "$scratch/clean.Dockerfile" "$scratch" >/dev/null
docker build --pull=false --network none --quiet --tag "$sentinel_image" --file "$scratch/sentinel.Dockerfile" "$scratch" >/dev/null
docker image save "$clean_image" | gzip -1 > "$scratch/clean.tar.gz"
docker image save "$sentinel_image" | gzip -1 > "$scratch/sentinel.tar.gz"

if ! bash "$repo_root/scripts/ci/check-image-secrets.sh" "$scratch/clean.tar.gz" > "$scratch/clean.log" 2>&1; then
  cat "$scratch/clean.log" >&2
  echo 'The clean synthetic image failed the secret check.' >&2
  exit 1
fi

mkdir -p "$scratch/scanner-error-bin"
cat > "$scratch/scanner-error-bin/docker" <<'DOCKER'
#!/usr/bin/env bash
echo 'synthetic scanner invocation failure' >&2
exit 42
DOCKER
chmod +x "$scratch/scanner-error-bin/docker"
scanner_error_path=$(cd -- "$scratch/scanner-error-bin" && pwd)
if PATH="$scanner_error_path:$PATH" bash "$repo_root/scripts/ci/check-image-secrets.sh" "$scratch/clean.tar.gz" > "$scratch/scanner-error.log" 2>&1; then
  echo 'The image secret check accepted a scanner execution error.' >&2
  exit 1
fi
if ! grep -Fq 'Image secret check failed.' "$scratch/scanner-error.log" ||
  grep -Fq 'synthetic scanner invocation failure' "$scratch/scanner-error.log"; then
  echo 'The image secret check did not handle scanner diagnostics safely.' >&2
  exit 1
fi

mkdir -p "$scratch/trivy"
gzip -dc "$scratch/sentinel.tar.gz" > "$scratch/trivy/image.tar"
if docker run --rm --network none -v "$scratch/trivy:/scan" "$scanner_image" image \
  --input /scan/image.tar --scanners secret --image-config-scanners secret \
  --format json --output /scan/findings.json --exit-code 1 --timeout 5m \
  > "$scratch/trivy/diagnostics" 2>&1; then
  echo 'Trivy accepted the image containing the synthetic sentinel.' >&2
  exit 1
fi
if [[ ! -s "$scratch/trivy/findings.json" ]]; then
  echo 'Trivy failed without producing a secret finding report.' >&2
  exit 1
fi
FINDINGS_FILE="$scratch/trivy/findings.json" node --input-type=module -e '
import { readFileSync } from "node:fs";

const report = JSON.parse(readFileSync(process.env.FINDINGS_FILE, "utf8"));
const findings = (report.Results ?? []).flatMap(result => result.Secrets ?? []);
const detectedSentinel = findings.some(finding => finding.RuleID === "aws-access-key-id" &&
  finding.Category === "AWS" && finding.Severity === "CRITICAL" &&
  finding.Title === "AWS Access Key ID");

if (!detectedSentinel) {
  console.error("Observed Trivy findings:", JSON.stringify(findings.map(({ RuleID, Category, Severity, Title }) => ({
    RuleID, Category, Severity, Title,
  }))));
  console.error("Trivy did not report the expected AWS access-key finding.");
  process.exit(1);
}
'

if bash "$repo_root/scripts/ci/check-image-secrets.sh" "$scratch/sentinel.tar.gz" > "$scratch/sentinel.log" 2>&1; then
  echo 'The image secret check accepted the synthetic sentinel.' >&2
  exit 1
fi
if grep -Fq "$sentinel_access_id" "$scratch/sentinel.log"; then
  echo 'The image secret check exposed the synthetic sentinel.' >&2
  exit 1
fi

echo 'Image secret check accepts a clean image, reports the expected AWS key finding, rejects it, and fails closed on scanner error.'
