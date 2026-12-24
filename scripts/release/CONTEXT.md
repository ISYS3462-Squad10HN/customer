# Customer Portal releases

GitHub-hosted main validation publishes component images to GHCR, and a release promotes one of them without rebuilding it. An operator on the private VM network verifies and pulls each approved digest. Use the [five-VM layout](../../infra/five-vm-layout.md) for workload placement. Keep guest addresses, credentials, backups and full deployment logs in the private environment.

## Choose the version

The Git tag `COMPONENT/vX.Y.Z` is the only source of a component's release version. The release scripts and workflows do not take it from `apps/web/package.json` or a Maven `pom.xml`, so those fields can stay behind the tag. Each component moves on its own. Raise only the component you release, by one step from its highest stable tag.

| Change since the last tag | From 1.0.0 onwards | Before 1.0.0 |
|---|---|---|
| Fix, dependency update or internal change that keeps behaviour compatible | Patch: `web/v1.4.2` to `web/v1.4.3` | Patch: `commerce-service/v0.0.4` to `commerce-service/v0.0.5` |
| New compatible behaviour, such as an optional field or a new page | Minor: `web/v1.4.3` to `web/v1.5.0` | Minor: `api-gateway/v0.0.3` to `api-gateway/v0.1.0` |
| Change that breaks a consumer, stored data or a configuration name | Major: `web/v1.5.0` to `web/v2.0.0` | Minor: `api-gateway/v0.1.0` to `api-gateway/v0.2.0` |

A `v0` release makes no compatibility promise, so a breaking change there raises the minor number and still needs a rollout note. Move a component to `v1.0.0` when its owner is ready to keep its interface stable. Reset the lower numbers to zero after a minor or major step. Never move a tag or reuse its number for another commit, even if its release failed. Running `draft` again for the same tag and commit is fine when it stopped before it created the release. The highest group on the generated page is a prompt for the step, and the owner still decides: Breaking changes suggests major, or minor before 1.0.0. Added suggests minor, and the rest suggest patch.

You do not type the previous tag. The script takes the highest well-formed lower tag of the same component and compares the numbers, so `v0.0.10` follows `v0.0.9`. For `changes` only, `--base COMPONENT/vX.Y.Z` names another tag of the same component when the page must cover a wider range. That tag must be an ancestor of the release tag. `draft` ignores `--base`.

`draft --dry-run` checks the version and the source without creating a tag. These results come from main at `66c6b60` on 23 December 2026:

| Command after `node scripts/release/notes.mjs draft --dry-run` | Result |
|---|---|
| `--tag commerce-service/v0.0.5 --sha 66c6b60…` | Accepted. The preview starts from `commerce-service/v0.0.4`. |
| `--tag api-gateway/v0.0.0 --sha 66c6b60…` | Refused: `The version must advance from api-gateway/v0.0.3.` |
| `--tag commerce-service/v0.0.3 --sha 66c6b60…` | Refused: `commerce-service/v0.0.3 already points at another commit.` |
| `--tag commerce-service/v0.0.5` with the commit of `v0.0.2` | Refused: `The release commit must be at or after commerce-service/v0.0.4 on the same history.` |
| `--tag commerce-service/v0.0.5-rc.1 --sha 66c6b60…` | Refused: `Expected a release tag of the form component/vX.Y.Z` |

`--sha` needs the full 40-character commit. The script checks that a version advances. It does not check that the size of the step matches the change, so the reviewer of the release confirms that.

## Publish

Run the steps from a clone whose `origin` is this repository, with the GitHub CLI signed in and the tags fetched with `git fetch origin --tags`. `node scripts/release/notes.mjs --help` lists the commands and options.

1. Restrict who can create, update or delete component release tags. Keep main protected and restrict write access to each GHCR package to the approved publishers. Enable GitHub secret scanning and push protection where available. Keep Actions credentials out of the registry images and keep private deploy credentials off GitHub.
2. Prepare the release from a reviewed main commit. Run `git fetch origin` first, because the script checks the commit against `origin/main`. `node scripts/release/notes.mjs changes --tag COMPONENT/vX.Y.Z` prints the change list of a tag that exists. `node scripts/release/notes.mjs draft --tag COMPONENT/vX.Y.Z --sha FULL_COMMIT --dry-run` previews the draft for a new tag. Both modes check the latest stable tag for this component on `origin`. The version must increase and the proposed source must be the same commit or a descendant of that tag’s commit. An older or divergent source is not a normal release; use the deployment rollback procedure instead. Without `--dry-run`, the script creates the tag and opens a draft release unless the tag already has a release. If it stops after creating the tag, run the same command again. The draft lists the merged pull requests that changed the component since the previous tag, grouped by the Conventional Commit type and scope in each pull request title. `feat` is Added, `fix` is Fixed, `perf` is Changed, `revert` is Removed and `deprecate` is Deprecated. Build, chore, CI, documentation, refactoring, style and test changes form one Internal line. A `deps` or `dependencies` scope, or a Dependabot author, is Dependencies, and a `security` type or scope is Security. A `!` after the type or a `BREAKING CHANGE:` footer puts the pull request under Breaking changes, which comes first. The labels `security` and `breaking-change` do the same when the repository has them. A title without a type stays under Other changes and is never dropped. Add any rollout note between the change list and the end of the page, in the present tense, and leave the marked block to the script.
3. Review the notes, then publish the draft as a stable release. A pre-release skips every job of the release workflow, so it publishes no image. The hosted [release workflow](../../.github/workflows/release.yml) validates the tag and main ancestry, finds the image that main published for that commit, checks main's attestation and scans the image again. The scan fails only on a critical finding with a fix available. The release then attests the same digest for its tag, adds the version tag to it and uploads the `release-COMPONENT` artifact with `component-release.json`. See [Which image a release uses](#which-image-a-release-uses). The [release page workflow](../../.github/workflows/release-page.yml) starts when that run completes and documents the release only when the run succeeded. It is the only workflow that may write releases. It checks that the run is the release run of that exact tag and commit, that its required jobs passed, and that a hosted attestation names the image for that tag, commit and run. It then adds the change list and the image, digest, source commit, run, scan result and attestation to the release page and attaches `component-release.json`. It replaces only its own two marked blocks, so hand-written notes survive. If it fails, the image is already published and the release run is unaffected: use the [recovery table](#recover-a-release-page) to find the cause, then run that workflow again. If the release run itself fails, the release stays published with no image section. Re-run its failed jobs, or fix the cause and release from a new tag. The release page workflow listens for the workflow name `Customer Portal service release`, so change `name:` in `release.yml` and `workflows:` in `release-page.yml` together. The signature check stays with the deployment gate below.
4. Record the approved tag, full commit and workflow run ID in the deployment change record. Download `release-COMPONENT` from that successful run with `gh run download RUN_ID --repo ISYS3462-Squad10HN/customer --name release-COMPONENT`. That artifact is the source for the deployment record. The copy of `component-release.json` on the release page is a convenience that any writer can replace. Use the approved tag and commit as independent inputs to the deploy script. The artifact expires 90 days after the run, so keep the record with the deployment evidence.
5. Refresh the changelog. Run `node scripts/release/refresh-changelog-pr.mjs --issue NUMBER` with the open issue that owns the refresh. It fetches the tags and opens a pull request from `docs/changelog-refresh` only when the changelog on `main` is stale. If that pull request is already open, it updates it. It uses your own `gh` login, leaves your files and staged work alone, and stops when the generator differs from `main` or a listed version has no published release. It refuses to touch `docs/changelog-refresh` when that branch holds any other change, so move that work first. It also stops if another refresh pushed during the run, so run it again. If the pull request later conflicts with `main`, close it and run the command again. To refresh by hand, fetch the tags, run `node scripts/release/refresh-changelog.mjs --write`, then run it with `--check` and commit the result in a pull request. To add the change list and the published image to a page that predates these steps, run the release page workflow from the Actions page, on `main`, with that release's run ID, before that run's artifact expires. The backfill leaves the existing hand-written text in place, including the sentence "The release workflow will build, scan, publish and attest this component independently". Delete that sentence by hand. `document` with `--rewrite` also removes it, at the cost of every hand-written note on the page. If a run stops on the hourly API limit of the Actions token, run it again after the reset time. To preview a page first, download that run's record and run `node scripts/release/notes.mjs document --tag COMPONENT/vX.Y.Z --record component-release.json --run RUN_ID --with-changes --dry-run`. `changes` accepts `--base COMPONENT/vX.Y.Z` to name the previous tag by hand.

## Which image a release uses

[Main validation](../../.github/workflows/main-validation.yml) tests, scans and publishes each component that a push changed. It tags the image `git-FULL_COMMIT` and attests its digest. Testing runs that image, and a release only adds `vX.Y.Z` to the same digest.

- **Release from the commit that built the image.** A push that did not change a component publishes no image for it, and the release run stops with `Main published no COMPONENT image`. Check before you publish, because a used version number cannot move to another commit: `docker buildx imagetools inspect ghcr.io/isys3462-squad10hn/customer-COMPONENT:git-FULL_COMMIT`.
- **Do not re-run a green main run for a commit you plan to release.** A complete re-run builds another image and moves `git-FULL_COMMIT` to it, and Testing does not deploy that commit again. When Testing has signed an acceptance, compare its `registry_digest` with the digest from the command above before you publish.
- **Release only commits that contain this process.** GitHub runs the release workflow of the tagged commit. A tag on a commit from before [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300) still builds a new image that Testing never ran.
- **Three hashes describe one image.** The registry digest is the hash of the registry manifest, and deployments use it. The image config ID is `config.digest` inside that manifest, and Testing's signed handoff uses it. The archive checksum in `COMPONENT.sha256` covers only the compressed CI file.
- **Testing acceptance.** After a healthy deployment, the Testing controller can sign `testing-acceptance-COMPONENT-FULL_COMMIT.json`. It names both hashes, the main run and an expiry 14 days later. Setup and format are in the [Testing delivery guide](../../infra/testing-cd/README.md#signed-acceptance).
- **What GitHub does not check.** The controller has read-only access to GitHub, so the release workflow cannot see an acceptance. The production side must refuse a release without a valid one. That check belongs to [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207).
- **Fixture builds.** Testing runs Discovery with synthetic search data. That image is labelled `io.roomscanner.fixture`, is never published and is never accepted, so Discovery cannot be released until main builds and Testing runs its normal image.
- **If the tested image is missing or does not match,** do not rebuild it for the tag. Merge a change or run a full Testing build, let Testing accept the new image, and release that commit under a new version. Production keeps its last healthy digest meanwhile.

`bash scripts/release/promote.test.sh` rehearses publishing and releasing against a temporary local registry. Component CI runs it on every pull request.

## Recover a release page

A failed page run does not change the published image or the release run, and it leaves hand-written notes alone. Open the failed step, fix the cause below, then run the release page workflow from the Actions page, on `main`, with the ID of the release run. A repeated run replaces the image block, keeps an existing change list and does not add a second file.

| What failed | What the page looks like | What to do |
|---|---|---|
| The tag check, because the run ID is not a stable release run ([example](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/51260933026)) | Unchanged, no file added | Find the run with `gh run list --workflow release.yml --branch COMPONENT/vX.Y.Z` and use its ID. A pre-release has no record, so leave its page as it is. |
| Nothing ran, because the release run failed | Unchanged, no file added | Re-run the failed jobs of the release run, or release from a new tag. The page workflow starts again when the release run succeeds. |
| The download, because the release run has not finished or uploaded no record | Unchanged, no file added | Wait for the release run to succeed, or fix it as above. |
| The download, because the record expired 90 days after the run | Unchanged, no file added | Leave the page as it is. Do not rebuild the tag or attach a record made by hand. If the release was deployed, its digest is in the deployment change record. |
| The record is unreadable or names another component, version, image or commit, or no hosted attestation matches it | Unchanged, no file added | Check whether the tag was moved after the run. If it was not, stop and treat the record as untrusted. |
| No published release exists for the tag | No page to change | Publish the release, then run the workflow again. |
| The attached `component-release.json` differs from the run's record | Text unchanged, file kept as it was | Compare both with the artifact from the release run, and find out whether the release was re-run or someone replaced the file. When the cause is known, a release approver removes the wrong file and runs the workflow again. |
| GitHub reports the attached file as incomplete or duplicated | Text unchanged | A release approver removes that file and runs the workflow again. |
| The page was edited during the run | Text unchanged, the verified file may already be attached | Run the workflow again. It keeps the new text. |
| A nested, repeated or unclosed release marker on the page | Unchanged, no file added | Repair the marker lines by hand, then run the workflow again. |
| The hourly API limit | Text unchanged, the verified file may already be attached | Run the workflow again after the reset time. |
| Any other network or GitHub error | Usually unchanged. The verified file may be attached, and the text may be updated if only the reply was lost. | Check the page, then run the workflow again. |

## Roll out on a private guest

Install Docker Engine 28.1 or newer with Compose 2.36 or newer, Git, Bash, jq, flock and the GitHub CLI on an x86-64 Linux guest. Provision the deployment root from a trusted clone of reviewed main. Fetch `origin/main` before verifying a new release so the operator can check ancestry locally. Use a dedicated operator with local Docker access, which grants control of the guest. Keep the guest isolated from the host management plane, home LAN and NAS shares. Allow egress to GHCR, the GitHub attestation service and the approved base image registries, or stage the pinned dependency images locally. If authentication is required, use read-only registry and GitHub credentials stored on the guest.

The deployment root must be writable only by the trusted operator or administrator. Store a `vm-role` file there containing `backend-a`, `backend-b`, `web` or `infra`. Create a separate `.env.vm` based on [the VM template](../../infra/.env.vm.example). Both files must be regular files owned by the deploy operator with mode 0600. Generate separate service credentials, for example with `openssl rand -hex 24`. Preserve the deployment records and known-good digests across releases.

```bash
export ROOMSCANNER_DEPLOY_ROOT=/opt/roomscanner
bash "$ROOMSCANNER_DEPLOY_ROOT/scripts/release/deploy.sh" component-release.json "$APPROVED_COMMIT" "$APPROVED_TAG"
```

The script checks the role, exact commit, official package, release ref and hosted-workflow attestation before changing containers. It deploys the digest, checks readiness and records success in `deployed/COMPONENT.json`. It attempts to restore the last successful image if the new one fails. If the session is interrupted, check the running digest and recorded release before resuming the same approved rollout. An image rollback cannot revert database migrations. For replicated services, check readiness and gateway routing after the first guest before updating the second. The PMS guest follows its own approved release and partner acceptance process.

## Verify before enabling access

- Review the release run, the exact commit, scan results and image digest. Retain redacted pass or fail evidence with the issue.
- Verify from the guest that management, NAS sharing protocols and unrelated home networks are unreachable. Verify that an unauthorized client cannot reach private service ports or ingress. Keep the ingress private until these checks and TLS pass.
- In staging, check that invalid provenance prevents rollout, a failed readiness check preserves the last healthy release, and a second guest can still serve traffic during a rolling update. Check HTTPS health and functionality through ingress.
- Keep sandboxes, fixtures and partner tests separate. Provision and verify any real PMS configuration through the cross-squad release gate.
