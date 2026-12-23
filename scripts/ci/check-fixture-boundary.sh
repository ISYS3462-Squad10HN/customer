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

# Copies the application files into one uncompressed archive, so names and text stay searchable.
archive=$(mktemp)
container=
trap 'rm -f "$archive"; [[ -z "$container" ]] || docker rm "$container" >/dev/null' EXIT
if [[ -d "$target" ]]; then
  tar -cf - -C "$target" . > "$archive"
else
  container=$(docker create "$target")
  path=/app
  [[ "$target" != roomscanner/web:* ]] || path=/usr/share/nginx/html
  docker cp "$container:$path" - > "$archive"
fi
# grep exits 1 when nothing matches. Any other failure must stop the check.
files=$(tar -tf - < "$archive" | { grep -vc '/$' || [[ $? -eq 1 ]]; })
[[ "$files" -gt 0 ]] || {
  echo "No application files found in $target" >&2
  exit 2
}

# A JAR keeps its file names readable, but compresses their content. Amakusa exists only in the
# fixture city list, so it finds that list inside a web bundle.
matches=$(grep -acE 'discovery/fixtures/|markets\.tsv|branches\.tsv|Amakusa' "$archive" || [[ $? -eq 1 ]])
found=absent
[[ "$matches" -eq 0 ]] || found=present
if [[ "$found" != "$expected" ]]; then
  echo "Discovery fixtures are $found in $target, expected $expected" >&2
  exit 1
fi
echo "Discovery fixtures are $found in $target, as expected"
