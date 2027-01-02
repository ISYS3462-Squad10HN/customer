#!/usr/bin/env bash
# Check the actual Testing web package, not the workspace bundle.
set -euo pipefail
image=$1
revision=$2
[[ "$revision" =~ ^[0-9a-f]{40}$ ]]
test "$(docker image inspect --format '{{index .Config.Labels "io.roomscanner.fixture"}}' "$image")" = true
test "$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")" = "$revision"
# The packaged files must carry both the CP-specific PP fixture metadata and PMS list.
# A registered PP city code alone is present in normal builds and is not fixture evidence.
docker run --rm --network none --entrypoint sh "$image" -ec '
  grep -R -E -q "JP-ABQ(\\\\t|[[:space:]])Amakusa(\\\\t|[[:space:]])Kumamoto" /usr/share/nginx/html/assets
  grep -R -q FR-LYS /usr/share/nginx/html/assets
'
echo "Testing web package has the expected revision, fixture label and both catalogues"
