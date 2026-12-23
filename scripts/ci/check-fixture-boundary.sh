#!/usr/bin/env bash
# Usage: check-fixture-boundary.sh <absent|present> <image or directory>
# Only Testing images may carry the synthetic provider catalogue.
set -euo pipefail
expected=$1
target=$2
[[ "$expected" == absent || "$expected" == present ]] || {
  echo 'Expected absent or present' >&2
  exit 2
}

# Streams the application files as an uncompressed archive, so names and text stay searchable.
if [[ -d "$target" ]]; then
  archive() { tar -cf - -C "$target" .; }
else
  container=$(docker create "$target")
  trap 'docker rm "$container" >/dev/null' EXIT
  path=/app
  [[ "$target" != roomscanner/web:* ]] || path=/usr/share/nginx/html
  archive() { docker cp "$container:$path" -; }
fi
files=$(archive | tar -tf - | grep -vc '/$' || true)
[[ "$files" -gt 0 ]] || {
  echo "No application files found in $target" >&2
  exit 2
}

# A JAR keeps its class names readable. Amakusa exists only in the fixture city list.
matches=$(archive | grep -acE 'discovery/fixtures/|Amakusa' || true)
found=absent
[[ "$matches" -eq 0 ]] || found=present
if [[ "$found" != "$expected" ]]; then
  echo "Discovery fixtures are $found in $target, expected $expected" >&2
  exit 1
fi
echo "Discovery fixtures are $found in $target, as expected"
