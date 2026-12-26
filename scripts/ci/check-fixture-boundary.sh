#!/usr/bin/env bash
# Usage: check-fixture-boundary.sh <absent|present> <image or directory>
# Only the Testing Discovery image may carry the synthetic provider catalogue. "absent" fails on any trace of it.
# "present" needs every fixture of the image, listed from this repository. Run it from the root.
set -euo pipefail
expected=$1
target=$2
[[ "$expected" == absent || "$expected" == present ]] || {
  echo 'Expected absent or present' >&2
  exit 2
}

# Copies the application files into one uncompressed archive, so names and text stay searchable.
work=$(mktemp -d)
archive=$work/image.tar
container=
label=
trap 'rm -rf "$work"; [[ -z "$container" ]] || docker rm "$container" >/dev/null' EXIT
if [[ -d "$target" ]]; then
  tar -cf - -C "$target" . > "$archive"
else
  container=$(docker create "$target")
  label=$(docker inspect --format '{{index .Config.Labels "io.roomscanner.fixture"}}' "$container")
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

if [[ "$expected" == absent ]]; then
  [[ -z "$label" ]] || {
    echo "$target has the label io.roomscanner.fixture=$label, expected none" >&2
    exit 1
  }
  # A JAR keeps its file names readable, but compresses their content. Amakusa exists only in the
  # fixture city list, so it finds that list inside a web bundle.
  matches=$(grep -acE 'discovery/fixtures/|markets\.tsv|branches\.tsv|Amakusa' "$archive" || [[ $? -eq 1 ]])
  [[ "$matches" -eq 0 ]] || {
    echo "Discovery fixtures are present in $target, expected absent" >&2
    exit 1
  }
  echo "Discovery fixtures are absent in $target, as expected"
  exit
fi

catalogue=apps/web/src/features/discovery/fixtures
package=io/roomscanner/customer/discovery/fixtures
classes=services/discovery-service/src/test/java/$package
files=$work/files
mkdir "$files"
tar -xf - -C "$files" < "$archive"
missing=()
[[ "$label" == true ]] || missing+=('label io.roomscanner.fixture=true')

# Usage: require_copy <repository file> <image file>
require_copy() {
  cmp -s "$1" "$files/$2" || missing+=("$2")
}

shopt -s nullglob
case "$target" in
  roomscanner/discovery-service:*)
    sources=("$classes"/*.java)
    for source in "${sources[@]}"; do
      name=$(basename "$source" .java)
      [[ "$name" == *Test || -s "$files/app/fixtures/$package/$name.class" ]] || missing+=("$name.class")
    done
    require_copy "$catalogue/markets.tsv" app/fixtures/markets.tsv
    require_copy "$catalogue/branches.tsv" app/fixtures/branches.tsv
    ;;
  *)
    echo "No fixtures are defined for $target" >&2
    exit 2
    ;;
esac
# An empty list would accept any image.
[[ ${#sources[@]} -gt 0 && -s "$catalogue/markets.tsv" && -s "$catalogue/branches.tsv" ]] || {
  echo 'No fixture sources found. Run this from the repository root.' >&2
  exit 2
}
if [[ ${#missing[@]} -gt 0 ]]; then
  echo "$target is missing ${#missing[@]} required fixtures:" >&2
  printf '  %s\n' "${missing[@]}" >&2
  exit 1
fi
echo "All required Discovery fixtures are present in $target"
