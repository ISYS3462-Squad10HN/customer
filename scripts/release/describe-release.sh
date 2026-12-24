#!/usr/bin/env bash
# Verifies the release that RELEASE_RUN built and writes candidate.json, run.json and shown.json.
# production-approval.yml runs it before and after the approval, and both results have to be the same.
set -euo pipefail
: "${RELEASE_RUN:?}" "${GITHUB_REPOSITORY:?}"
[[ "$RELEASE_RUN" =~ ^[0-9]+$ ]]
python3 -B scripts/release/verify-bootstrap-set.py --service-run "$RELEASE_RUN" > candidate.json
gh api "repos/$GITHUB_REPOSITORY/actions/runs/$RELEASE_RUN" > run.json
gh api "repos/$GITHUB_REPOSITORY/releases/tags/$(jq -er .record.tag candidate.json)" > release.json
python3 -B scripts/release/production_approval.py describe candidate.json run.json release.json > shown.json
