#!/usr/bin/env bash
set -euo pipefail

compose=(docker compose -f infra/compose.dev.yml -f infra/compose.performance.yml)
mkdir -p perf-results
status=0
"${compose[@]}" run --rm --no-deps -T loadgen | tee perf-results/k6.log || status=$?
node --input-type=module -e '
  import { readFileSync, writeFileSync } from "node:fs";
  const prefix = "ROOMSCANNER_K6_SUMMARY ";
  const line = readFileSync("perf-results/k6.log", "utf8").split(/\r?\n/).find(row => row.startsWith(prefix));
  if (!line) throw new Error("k6 did not emit a summary");
  const json = JSON.parse(line.slice(prefix.length));
  writeFileSync("perf-results/k6-summary.json", JSON.stringify(json, null, 2) + "\n");
  for (const [name, metric] of Object.entries(json.metrics)) {
    for (const [gate, result] of Object.entries(metric.thresholds ?? {})) {
      console.log(name + " " + gate + " " + (result.ok ? "PASS" : "FAIL"));
    }
  }
'
exit "$status"
