#!/usr/bin/env bash
set -euo pipefail
umask 077

scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
gzip -dc -- "$1" > "$scratch/image.tar"
scanner=aquasec/trivy:0.76.2@sha256:8f6bb947dbc528902e11f2f5be52f7b519f6a39d5d148f41166f2040499768fb
# Scanner findings can contain sensitive material. Keep every result and diagnostic local to this step.
if ! docker run --rm --network none -v "$scratch:/scan" "$scanner" image \
  --input /scan/image.tar --scanners secret --image-config-scanners secret \
  --format json --output /scan/findings.json --exit-code 1 --timeout 5m >"$scratch/diagnostics" 2>&1 ||
  [[ ! -s "$scratch/findings.json" ]]; then
  echo 'Image secret check failed. Inspect the image in a private environment before release.' >&2
  exit 1
fi
