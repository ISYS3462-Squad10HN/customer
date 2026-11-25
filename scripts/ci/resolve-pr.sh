#!/usr/bin/env bash
set -euo pipefail

: "${PR_NUMBER:?enter an open pull request number}"
if [[ ! "$PR_NUMBER" =~ ^[1-9][0-9]*$ ]]; then
  echo 'Enter a positive pull request number.' >&2
  exit 1
fi

repo="repos/$GITHUB_REPOSITORY"
pr=$(gh api "$repo/pulls/$PR_NUMBER")
if ! jq -e '.state == "open" and (.base.ref == "main" or .base.ref == "develop") and .mergeable == true' <<< "$pr" >/dev/null; then
  echo 'The PR must be open, target main or develop, and have a test merge commit. Retry once GitHub has calculated mergeability.' >&2
  exit 1
fi

head=$(jq -r '.head.sha' <<< "$pr")
base=$(jq -r '.base.sha' <<< "$pr")
merge=$(jq -r '.merge_commit_sha' <<< "$pr")
parents=$(gh api "$repo/git/commits/$merge" --jq '[.parents[].sha] | join(" ")')
if [[ "$parents" != "$base $head" ]]; then
  echo 'The PR test merge commit does not match the current base and head. Retry once GitHub refreshes it.' >&2
  exit 1
fi

revision_dir=$(mktemp -d)
candidates=$(for sha in "$head" "$merge"; do
  gh api --method GET "$repo/actions/workflows/ci.yml/runs" --paginate \
    -f event=pull_request -f status=success -f "head_sha=$sha" -F per_page=100 \
    --jq '.workflow_runs[] | [.id, .run_attempt] | @tsv' || exit 1
done)

while IFS=$'\t' read -r run attempt; do
  [[ -n "$run" ]] || continue
  name="pr-revision-$attempt"
  artifacts=$(gh api "$repo/actions/runs/$run/artifacts?name=$name" --jq '[.artifacts[] | select(.expired == false)] | length')
  [[ "$artifacts" == 1 ]] || continue
  attempt_dir="$revision_dir/$run-$attempt"
  gh run download "$run" --repo "$GITHUB_REPOSITORY" --name "$name" --dir "$attempt_dir"
  revision="$attempt_dir/pr-revision.json"
  if ! jq -e --argjson number "$PR_NUMBER" --arg head "$head" --arg base "$base" --arg merge "$merge" \
    '.number == $number and .head == $head and .base == $base and .merge == $merge and
      (.images | type == "array" and all(.[]; type == "string" and test("^[a-z][a-z0-9-]*$")))' \
    "$revision" >/dev/null; then
    continue
  fi
  images=$(jq -r '.images | join(" ")' "$revision")
  printf 'merge=%s\nhead=%s\nbase=%s\nrun=%s\nimages=%s\n' "$merge" "$head" "$base" "$run" "$images" >> "$GITHUB_OUTPUT"
  printf 'Using passing component CI run %s for PR #%s at %s.\n' "$run" "$PR_NUMBER" "$merge"
  exit 0
done < <(sort -t $'\t' -k1,1nr -u <<< "$candidates")

echo 'No successful component CI run with valid evidence for this PR revision. Run or re-run component CI first.' >&2
exit 1
