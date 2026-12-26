# Automatic RoomScanner testing delivery

This is the testing-only part of #208 and includes #230 main validation. Prod
tags, manual rollout, credentials, network and tunnel are unchanged.

When enabled on protected main, CI chooses the last green proof-bearing
ancestor, not the last push, and runs the existing path-sensitive CI planner.
Only changed app images are built and scanned. First build, invalid/missing
ancestor or explicit recovery does a full build. The public workflow emits
only existing CI artifact types and non-private workflow job metadata.
The controller verifies latest protected main, trusted workflow/run/attempt,
ancestor chain, archive ZIP digest, inner checksum, Docker identity and
labels. It reads the checkpoint from the guest, transfers only changed
images, and signs the exact target and per-image source revisions. The guest
verifies the proof, applies only changed services and records state only after
health and the browser-facing Tokyo fixture probe. With Testing CD enabled,
a documentation-only push is a delivery no-op, even with force-full: it
publishes no source proof, signs no handoff, does not run the guest apply or
fixture probe, and leaves the guest receipt unchanged. It does not cancel a
pending runtime change. When pushes overlap, the controller only reconciles an eligible push whose SHA
still matches current protected main. The next eligible runtime push can carry forward earlier verified component
changes not yet deployed. A signed zero-image runtime candidate still verifies
the existing stack and requires the fixture probe before advancing the guest
receipt. Pending or failed checks never deploy. The manual CI smoke is not a
deployment.

## Provisioning checklist (do not activate during PR review)

1. Merge after review and run the disposable integration rehearsal with fake
   data. Pin the workflow's numeric ID from the actual merged main workflow,
   not a branch copy. Review the previous and future CI artifact content
   policy as public-source-only. Set repository variable
   ROOMSCANNER_TESTING_PUBLIC_SOURCE_ONLY='true' only after this review.
   Leave it unset to retain normal diff-scoped CI with no CD proof. Never
   put secrets, private dependencies or config in those image archives.
2. Provision isolated Linux pull controller with HTTPS egress to GitHub and
   a specifically approved route to VM6. Keep VM6 on its isolated private
   interface; no outbound route change, no prod bridge, NAS runner or new
   public ingress. Install the reviewed poller/transport files, don't run a
   deploy candidate's code on the controller. Create roomscanner-poll with no
   Docker/sudo and writable state only. Install the supplied systemd service
   and timer, using service name for poller Python script and transport path
   /usr/local/libexec/roomscanner-testing-transport. In the root-owned poll.env
   set ROOMSCANNER_WORKFLOW_ID to the pinned numeric ID and
   ROOMSCANNER_PUBLIC_SOURCE_AUDITED=true. Provision short-lived read-only
   GitHub App credentials scoped to Customer Contents and Actions Read (and
   refresh outside the pull service). The distinct manifest signing private
   key is available only to the isolated controller process, not the guest or
   GitHub. Neither key may be reused for prod.
3. Install root-owned /etc/roomscanner-testing-controller/ssh_config. For
   literal alias roomscanner-testing-ingest pin the VM6 private HostName,
   port, host-key alias and root-owned known_hosts record. Use
   User roomscanner-ingest, BatchMode yes, IdentitiesOnly yes,
   StrictHostKeyChecking yes, a short ConnectTimeout and
   ForwardAgent no/ClearAllForwardings yes. IdentityFile points to the
   owner-only testing transport key. Never auto-accept an unknown host key.
4. On VM6 follow scripts/deploy/testing/README.md. Use independent
   roomscanner-ingest and roomscanner-deploy accounts. The intake user has no
   Docker/sudo or inbox write; disable any alternate SSH authentication and
   install the controller key with
   restrict,command="/usr/local/libexec/roomscanner-testing-ingress".
   Only the socket service runs the fixed, signed guest apply as the testing
   deployment account. Install the two ingress systemd units; make the
   private inbox /var/lib/roomscanner-testing/inbox available only to the
   deployment account. Preserve existing testing stack resources and
   Cloudflare tester group. Do not install these units on production.
5. Under #273/#229, verify live that a docs-only main push leaves the source
   proof and guest receipt unchanged, even with force-full. Then verify that
   the next eligible exact-main runtime push carries forward any pending
   runtime change and passes the browser-facing Tokyo fixture probe before
   the guest receipt advances. Also record a one-service rollout, overlapping
   runtime pushes coalesced to the latest eligible exact main, health
   failure/rollback, and positive/negative Cloudflare Access. PR CI uses the
   normal service image and does not prove signed Testing or rollback. Keep
   the #227 isolated demo memory check separate from the 2 GiB smoke. Retain signed bundles and
   [replay a failed update](../../scripts/deploy/testing/README.md#replay-a-failed-update)
   from the original bundle. Image rollback is not database
   rollback; schema/data changes require separate compatibility, backup and
   restoration rehearsal, never silently promote a destructive migration.

Expired artifacts or a checkpoint outside a sparse proof chain fail closed.
Address the underlying failure and use a fresh reviewed push to protected
main. If fresh full-build evidence is needed, set
`ROOMSCANNER_TESTING_FORCE_FULL='true'` before that push. Manual dispatch
cannot promote. Verify the signed guest checkpoint and unset the
flag after successful recovery; never advance the checkpoint by hand.

## Signed acceptance

With the optional drop-in `roomscanner-testing-acceptance.conf`, the controller signs one record for each component image that a deployment replaced. It signs only after the guest reports the new revision as its healthy state. It saves the record before it activates the bundle. If the connection drops, the write fails or an administrator [replays the update](../../scripts/deploy/testing/README.md#replay-a-failed-update), the next poll that finds this revision healthy signs the saved record. A failed update gets no record. Neither does a replay when two runs of the same commit delivered different images, because the revision does not say which one runs. To release that component, deploy a new image of it. Without the drop-in, the controller signs no acceptance.

Testing accepts only a main run that succeeded completely, and that includes its **Publish the checked main images** job. If GHCR or the attestation service fails, re-run the failed job. Testing keeps its last healthy images until that succeeds, with or without the drop-in.

| Field | Meaning |
|---|---|
| `schema`, `target`, `repository`, `component` | `1`, `roomscanner-main-testing`, the Customer repository URL and the component name |
| `source_revision` | The commit that built the image. The release tag must point at it |
| `image`, `registry_digest` | The GHCR name and the digest that a release promotes |
| `image_config_id` | The image that Testing ran. It equals `config.digest` in the registry manifest |
| `testing_revision` | The main commit that Testing ran when it passed |
| `build_run` | `id` and `attempt` of the main validation run |
| `accepted_at`, `expires_at` | UTC times like `2026-12-24T04:30:00Z`, 14 days apart |

Each `testing-acceptance-COMPONENT-SOURCE_REVISION.json` has a detached SHA-256 signature in `.json.sig`. The record does not depend on GitHub's build artifacts, which expire after 7 days. The registry keeps the image and GitHub keeps its attestation, so a release can use the record for its full 14 days. The 7 days limit only how long Testing can wait before it first deploys an image. After that, build every component again: set the repository variable `ROOMSCANNER_TESTING_FORCE_FULL` to `true` before a fresh push that is not documentation only, and remove it afterwards.

The signature arrives first. Check it with the public key:

```bash
openssl dgst -sha256 -verify testing-acceptance.pub -signature FILE.json.sig FILE.json
```

To set it up, a controller administrator:

1. Creates a new key pair for this purpose only, and installs the private key before the drop-in. systemd does not start the poller when that file is missing, which stops Testing deployments. Never reuse the handoff key or a production key. The private key stays on the controller. Production and GitHub get only the public key: add it as `infra/testing-cd/testing-acceptance.pub` in a reviewed pull request. Until then every release stops.
2. Provides the folder in the drop-in. The poller account may write to it. Production reads it and must not write to it.
3. Installs the current poller and the drop-in, reloads systemd, and checks the next deployment for a record that verifies.

To release a component, an administrator hands its record and signature to the release owner, who [attaches both to the draft release](../../scripts/release/CONTEXT.md#publish). The controller itself never writes to GitHub. To replace the key, change the public key on main first. Records signed with the old key stop working at once.

A missing folder or a damaged record never blocks Testing. The records wait in the controller's state folder and the next poll tries again. The journal names a damaged record on every poll until an administrator deletes it. An image without a registry copy, such as fixture Discovery, is deployed and gets no record. If the registry copy differs from the image that Testing would run, the rollout stops.
