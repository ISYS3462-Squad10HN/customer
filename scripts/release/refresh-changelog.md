# Refresh the component changelog

Run `node scripts/release/refresh-changelog-pr.mjs --issue NUMBER` from a
checkout of current main. It makes the checks below and opens or updates the
one refresh pull request from `docs/changelog-refresh`. If it says that a pull
request already exists, run it again. Use the manual steps only when the
command cannot run.

## Manual steps

Run this after publication, not in component-image publishing. Use a clean
refresh checkout based on current main, with the canonical repository as
origin and GitHub CLI authenticated for repository reads.

1. Fetch all tags `git fetch origin --tags`. Compare the component version tag
   names against all published component releases; if either set differs,
   stop and resolve publication/history before generating.
2. Run `node scripts/release/refresh-changelog.mjs --write`. The wrapper runs
   the existing notes generator twice, rejects changing/empty output, and
   replaces the existing file only after successful verification.
3. Review `git diff -- CHANGELOG.md`, then run
   `node scripts/release/refresh-changelog.mjs --check`. No diff means no
   refresh PR. If changed, use a single maintainer-owned refresh branch and
   update its existing PR instead of opening a duplicate.
4. Before opening/updating the PR, recheck the current tag and release sets.
   If publication advanced, pull the refresh branch, fetch again and
   regenerate the whole changelog. Do not append independently generated
   snapshots or force-push over a concurrent refresh.

On stale, failed or unstable generation, keep the previous file and rerun
after fixing the reported problem. The check is read-only and exits nonzero
when stale; it is deliberately independent of image publishing.
