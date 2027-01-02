#!/usr/bin/env bash
# Usage: check-fixture-boundary.sh <image or directory>
# Fails on any trace of the synthetic partners. Only the Testing Discovery image may carry them.
set -euo pipefail
target=$1

# One uncompressed archive keeps the names inside a JAR searchable.
work=$(mktemp -d)
archive=$work/image.tar
container=
trap 'rm -rf "$work"; [[ -z "$container" ]] || docker rm "$container" >/dev/null' EXIT
if [[ -d "$target" ]]; then
  tar -cf - -C "$target" . > "$archive"
else
  container=$(docker create "$target")
  label=$(docker inspect --format '{{index .Config.Labels "io.roomscanner.fixture"}}' "$container")
  [[ -z "$label" ]] || {
    echo "$target has the label io.roomscanner.fixture=$label, expected none" >&2
    exit 1
  }
  path=/app
  [[ "$target" != roomscanner/web:* ]] || path=/usr/share/nginx/html
  docker cp "$container:$path" - > "$archive"
fi

# An empty copy must not pass as clean.
tar -tf "$archive" | grep -v '/$' > "$work/files" || {
  echo "No application files found in $target" >&2
  exit 2
}
# Amakusa itself is a registered PP city; only the CP fixture carries the region
# field after this code/name. Check literal tab-separated data and JS-escaped tabs.
# Retain path, fixture resource, class and shared-catalogue sentinels.
if grep -aqE 'discovery/fixtures/|markets\.tsv|branches\.tsv|JP-ABQ(\\t|[[:space:]])Amakusa(\\t|[[:space:]])Kumamoto|FR-LYS|FixturePmsHotel' "$archive"; then
  echo "Discovery fixtures are present in $target, expected none" >&2
  exit 1
fi
echo "No Discovery fixtures in $target"
