# Customer Portal releases

GitHub-hosted CI publishes component images to GHCR. An operator on the private VM network verifies and pulls each approved digest. Use the [five-VM layout](../../infra/five-vm-layout.md) for workload placement. Keep guest addresses, credentials, backups and full deployment logs in the private environment.

## Publish

1. Restrict who can create, update or delete component release tags. Keep main protected and restrict write access to each GHCR package to the approved publishers. Enable GitHub secret scanning and push protection where available. Keep Actions credentials out of the registry images and keep private deploy credentials off GitHub.
2. Prepare the release from a reviewed main commit with `node scripts/release/notes.mjs draft --tag COMPONENT/vX.Y.Z --sha FULL_COMMIT`. The script refuses a version that does not advance from the latest tag of the component, creates the tag and opens a draft release. The draft lists the merged pull requests that changed the component since the previous tag, grouped by the Conventional Commit type in each pull request title. A title without a type stays under Other changes. Add any rollout note between the change list and the end of the page, in the present tense, and leave the marked block to the script.
3. Review the notes, then publish the draft as a stable release. The hosted [release workflow](../../.github/workflows/release.yml) validates the tag and main ancestry, runs the existing component gates and scans the resulting image. The image job checks for credentials before uploading the archive. The release publishes the image and attests its digest. When that run succeeds, the [release page workflow](../../.github/workflows/release-page.yml) starts. It is the only workflow that may write releases. It checks that the run is the release run of that exact tag and commit, that its required jobs passed, and that a hosted attestation names the image for that tag, commit and run. It then adds the image, digest, source commit, run and attestation to the release page and attaches `component-release.json`. It replaces only its own marked block, so hand-written notes survive. If it fails, the image is already published and the release run is unaffected: fix the cause and run that workflow again from the Actions page, on the default branch, with the release run ID. The signature check itself stays with the deployment gate below.
4. Record the approved tag, full commit and workflow run ID in the deployment change record. Download `release-COMPONENT` from that successful run with `gh run download RUN_ID --repo ISYS3462-Squad10HN/customer --name release-COMPONENT`, or take `component-release.json` from the release page. Use the approved tag and commit as independent inputs to the deploy script.
5. Refresh the changelog. Fetch the tags, run `node scripts/release/notes.mjs changelog > CHANGELOG.md` and commit the result in a pull request. To add the published image to a page that predates these steps, run the release page workflow from the Actions page, on the default branch, with that release's run ID. To preview the page first, download that run's record and run `node scripts/release/notes.mjs document --tag COMPONENT/vX.Y.Z --record component-release.json --run RUN_ID --with-changes --dry-run` from a clone that has the tags.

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
