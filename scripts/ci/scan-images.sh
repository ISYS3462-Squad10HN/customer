#!/usr/bin/env bash
set -euo pipefail
shopt -s nullglob

archives=(ci-images/*.tar.gz)
if (( ${#archives[@]} == 0 )); then
  echo 'No selected component images were downloaded' >&2
  exit 1
fi
mkdir -p scan-results
scratch=$(mktemp -d)
trap 'rm -f "$scratch/image.tar"; rmdir "$scratch"' EXIT

for archive in "${archives[@]}"; do
  name=$(basename "$archive" .tar.gz)
  sha256sum --check "ci-images/$name.sha256"
  gzip -dc "$archive" > "$scratch/image.tar"
  docker run --rm \
    -v roomscanner-ci-trivy:/root/.cache/trivy \
    -v "$scratch:/input:ro" -v "$PWD/scan-results:/output" \
    aquasec/trivy:0.76.2 image --input /input/image.tar --scanners vuln \
    --severity HIGH,CRITICAL --format json --output "/output/$name.json" --timeout 5m
  test -s "scan-results/$name.json"
done

node --input-type=module -e '
  import { readdirSync, readFileSync } from "node:fs";
  for (const file of readdirSync("scan-results").filter(name => name.endsWith(".json"))) {
    const report = JSON.parse(readFileSync("scan-results/" + file, "utf8"));
    const findings = (report.Results ?? []).flatMap(result => result.Vulnerabilities ?? []);
    const actionable = findings.filter(finding => finding.Severity === "CRITICAL" && finding.FixedVersion);
    console.log(file + ": " + findings.length + " high/critical findings; " + actionable.length + " fixable critical");
    for (const item of actionable) console.error(item.VulnerabilityID + " " + item.PkgName + " fixed in " + item.FixedVersion);
    if (actionable.length) process.exitCode = 1;
  }
'
