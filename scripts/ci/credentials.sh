#!/usr/bin/env bash
set -euo pipefail
: "${GITHUB_ENV:?run this script in GitHub Actions}"
for variable in REGISTRY_PASSWORD DATA_ADMIN_PASSWORD IDENTITY_PASSWORD DISCOVERY_PASSWORD COMMERCE_PASSWORD EVENT_PASSWORD NOTIFICATION_PASSWORD REVIEW_PASSWORD; do
  password=$(openssl rand -hex 24)
  printf '::add-mask::%s\n' "$password"
  printf '%s=%s\n' "$variable" "$password" >> "$GITHUB_ENV"
done
