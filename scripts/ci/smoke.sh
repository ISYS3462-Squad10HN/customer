#!/usr/bin/env bash
set -euo pipefail

: "${ROOMSCANNER_IMAGE_TAG:?set a smoke-only tag}"
compose=(docker compose -f infra/compose.dev.yml)
"${compose[@]}" config --quiet

shopt -s nullglob
for image in ci-images/*.tar.gz; do
  docker load --input "$image"
done

missing=()
modules=()
components=$("${compose[@]}" config --format json | node -e '
  const config = JSON.parse(require("node:fs").readFileSync(0, "utf8"));
  for (const [name, service] of Object.entries(config.services)) {
    console.log(name + "\t" + (service.build?.args?.MODULE_PATH ?? ""));
  }
')
while IFS=$'\t' read -r service module; do
  if docker image inspect "roomscanner/$service:$ROOMSCANNER_IMAGE_TAG" >/dev/null 2>&1; then
    continue
  fi
  missing+=("$service")
  if [[ "$service" == web ]]; then
    (
      cd apps/web
      npm ci
      npm run build
    )
  else
    if [[ -z "$module" ]]; then
      printf 'Missing Maven module path for %s\n' "$service" >&2
      exit 1
    fi
    modules+=("$module")
  fi
done <<< "$components"

if (( ${#modules[@]} )); then
  scope=$(IFS=,; printf '%s' "${modules[*]}")
  mvn --batch-mode --no-transfer-progress -pl "$scope" -am -Dmaven.test.skip=true package
fi
if (( ${#missing[@]} )); then
  "${compose[@]}" build "${missing[@]}"
fi

"${compose[@]}" up --detach --no-build
bash infra/smoke-stack.sh
