#!/usr/bin/env bash
# Usage: check-fixture-boundary.sh <absent|present> <image or directory>
# Only Testing images may carry the synthetic provider catalogue. "absent" fails on any trace of it.
# "present" needs every fixture of that image, listed from this repository. Run it from the root.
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
trap 'rm -rf "$work"; [[ -z "$container" ]] || docker rm "$container" >/dev/null' EXIT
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

if [[ "$expected" == absent ]]; then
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
  roomscanner/web:*)
    sources=("$catalogue"/*.webp)
    for source in "${sources[@]}"; do
      require_copy "$source" "html/src/features/discovery/fixtures/$(basename "$source")"
    done
    # The web build inlines the city list into its scripts. It leaves branches.tsv out on purpose,
    # because only the development map reads that file.
    cut -f2 "$catalogue/markets.tsv" | tr -d '\r' | sort -u > "$work/wanted"
    cat /dev/null "$files"/html/assets/*.js > "$work/scripts"
    { grep -oaF -f "$work/wanted" "$work/scripts" || [[ $? -eq 1 ]]; } | sort -u > "$work/bundled"
    while IFS= read -r value; do
      missing+=("city $value")
    done < <(comm -23 "$work/wanted" "$work/bundled")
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
