# Apply verified main images to the isolated testing guest

This entry point updates an existing **RoomScanner testing** stack on the isolated VM6. It is not an installer, a production release command, or a feature-acceptance claim. Do not activate any remote or automatic invocation until the reviewed PR merges. Keep the public tester hostname behind the existing Cloudflare tester policy, and leave production separate.

## Admin bootstrap (once, after merge)

- Provision the root-owned, non-group/world-writable files /etc/roomscanner-testing/target.json and /etc/roomscanner-testing/handoff.pub on VM6 only. Target JSON has machine_id (read locally from /etc/machine-id), project (roomscanner-feature-testing), stack_directory (absolute real path to the admin-controlled roomscanner-feature-test directory), state_directory (a precreated, mode 0700 directory owned by the deployment account beneath a root-controlled parent, with a precreated regular lock file owned by the deployment account), and inbox (absolute private local transport inbox). An existing user-writable home snapshot is deliberately rejected. Before activation, move/copy the reviewed Compose files (`COMPOSE_FILES` in apply.py), `nginx/testing.conf`, .env and data bootstrap sources to /srv/roomscanner-feature-test with a root-controlled directory chain and files owned by root, not writable by group/others. Inspect all Compose inputs and includes; do not import user-writable files. Preserve project name, volumes, existing synthetic data, and approved TLS material. Configure .env read access for only the deployment account as needed (e.g., root-owned mode 0640 with a dedicated group).
- Install the reviewed apply.py as the root-owned /usr/local/sbin/roomscanner-apply-testing executable. Invoke it on VM6 as /usr/local/sbin/roomscanner-apply-testing --source-sha <full SHA> --bundle <absolute inbox>/<full SHA>. The account receiving artifacts must not have Docker or general deployment privileges, or write access to these root-owned files, the apply script, or the stack configuration. Use a separate authorized local deployment account/service; no SSH or Docker control permitted from the ingestion identity. An authenticated transport hands off a closed, private, read-only-to-ingestion final bundle to the deployment account using an atomic rename or copy+rename after verification. Keep the signing key off both the guest and ingestion account. The adapter's --current mode emits only the reconciled active SHA, or bootstrap before its first managed rollout; it fails on drift or an uncommitted journal. If an update is interrupted or fails, follow [Replay a failed update](#replay-a-failed-update); do not overwrite the state pointer. The signer checks repository/run/context, current exact verified protected main, authorized ancestry from the deployed baseline, complete image scope, and migration compatibility before issuing a signature.
- Keep those Compose files, `nginx/testing.conf` and the private .env on the guest. Do not put secrets in artifacts. All app and data services must already be running and healthy; the local test services intentionally remain on one isolated VM, attached to br1, without default routes. No automated deployment of base infra (Postgres, Kafka, Redis, TLS, firewall, DNS or tunnel) is handled here.
- Unit IDs: identity-service, discovery-service, commerce-service, event-service, notification-service, review-service, service-registry, api-gateway, web. Bundle folder name is the full SHA. It holds testing-manifest.json, detached OpenSSL SHA256 RSA/ECDSA testing-manifest.sig, and one canonical Docker save gzip archive <unit>.tar.gz for each selected unit. Signed JSON keys: schema (1), target (roomscanner-main-testing), repository (https://github.com/ISYS3462-Squad10HN/customer), ref (refs/heads/main), revision (full SHA), base_revision (prior accepted full SHA, or bootstrap for all units), and images (map from unit to object with sha256 of archive and id equal to Docker image config ID, sha256:hex, and source_revision as the exact full protected-main revision that built that unit). The trusted signer must verify that each source revision lies on the target’s verified main ancestry and remains the newest applicable build for that component. Before image load, only the single canonical tag roomscanner/<unit>:ci-<source_revision>, signed Docker config ID derived independently from the config bytes, and matching OCI source/revision labels are accepted. Docker with the containerd image store reports the OCI manifest digest as the image ID instead. The guest accepts that ID only when the archive binds it to the signed config ID and the listed layers, and `active.json` then records the ID that Docker reports. Unexpected mounts, public port binds, hooks, devices, or privilege options are rejected. Scope declaration is made by the trusted signer, not by any PR runner or the guest. On bootstrap the signed bundle must include all nine images; when a later verified commit changes selected units, the rest keep their previous verified IDs. A signed zero-image runtime candidate contains no archives and advances the marker only after unchanged images, service health and the fixture probe are verified. The controller skips documentation-only pushes, even with force-full: no source proof, handoff, guest apply, fixture probe or receipt change. Output includes archive count/bytes and names of containers updated. This avoids raw JAR overlays and preserves the verified OCI image chain.
- The signed manifest also names the main workflow (`workflow`) and every verified CI run behind the release (`runs`: revision, run ID and attempt). These identify the CI that tested the code. The verifier is the poller, and its proof is the signature made with the handoff key. An image's `source_revision` points to the run that built it. The guest does not check these fields, and older bundles without them stay valid. A retained bundle cannot be replaced by a different manifest for the same revision. So after a failed update, a re-run of one of its CI runs or a new poller makes the retry refused. [Replay the original bundle](#replay-a-failed-update) instead of deleting or editing it. Install a new poller only when Testing is already on the latest main.

## Nginx in front of the web container

[compose.testing-ingress.yml](../../../infra/compose.testing-ingress.yml) adds the nginx ingress from the C4 frontend view. It takes 127.0.0.1:3000 and passes every request to the web container, which is then reachable only inside the `edge` network. The tunnel already ends at 127.0.0.1:3000, so it needs no change. Cloudflare ends TLS, so [testing.conf](../../../infra/nginx/testing.conf) listens on plain HTTP and otherwise keeps the headers and routing of the HTTPS ingress.

The guest script checks the Compose files and running containers in `--current` and before and after each deployment. Only nginx publishes the application port on loopback. Web serves the frontend and forwards `/api/` to the gateway over `edge`. The gateway also joins `app` for service calls. Neither web nor gateway publishes a host port. The readiness check reads the gateway's current private `app` address from Docker. The poller never replaces nginx. Load any new nginx image on the guest before switching.

To add it to a guest that still publishes web directly:

1. Pause automatic deployments, so that the active SHA cannot change before step 5. Stop `roomscanner-testing-poll.timer` on the controller and `roomscanner-retain.timer` on the guest, and wait until neither service is running. Then run `--current` and write down the SHA. If it reports a pending deployment, stop here and recover that first. Keep a copy of the installed guest script.
2. Take an exclusive `flock` on the `lock` file in the state directory. Copy `compose.testing-ingress.yml` and `nginx/testing.conf` into the stack directory, owned by root, mode 0644 in a 0755 folder.
3. Run Compose as `Stack` in apply.py does: with `--project-name roomscanner-feature-testing`, the stack directory as `--project-directory`, its `.env` as `--env-file`, every file in `COMPOSE_FILES` and last the `images.json` release overlay. Use this order: `create nginx`, `up -d --no-deps --no-build --pull never api-gateway web`, `start nginx`. Web must give up port 3000 before nginx can take it. The site is away during the switch.
4. Check `/healthz`, a search and the `Content-Security-Policy` header on 127.0.0.1:3000. Install the new guest script. Release the lock before the next step, because `--current` takes it itself and refuses while it is held.
5. Run `--current`. It must print the SHA from step 1. If any check fails, undo the switch as below. Start both timers again only after this check, or the one after the undo, has passed.

To undo it, keep the timers stopped, or stop them as in step 1. Take the lock, remove the nginx container, run the same `up` for gateway and web without `compose.testing-ingress.yml`, restore the earlier guest script and remove the two files. Then release the lock and run `--current` with the restored script. It must print the same SHA.

### Remove the gateway host port on an existing Testing ingress

1. Follow step 1 above, then take the lock. Back up the current ingress overlay and guest script. Use the reviewed files from the same merged revision, including any installed fixture support. Check the rendered Compose configuration for the existing project with its signed image overlay. Confirm the gateway image matches the active checkpoint.
2. Install the new `compose.testing-ingress.yml` and recreate only the gateway with the Compose arguments above and `up -d --no-deps --no-build --pull never --force-recreate api-gateway`. Keep the current nginx and web containers. Install the matching guest script.
3. Verify no published gateway port, HTTP 200 readiness on its current private app address, and Tokyo search through port 3000. Check the ingress headers and, if enabled, verify the standalone room route and trusted proxy addresses. Release the lock and run `--current` as the deployment account. Resume both timers after the original SHA is confirmed.
4. On failure, stop or keep both timers stopped. Under the lock restore the previous overlay and script together, then recreate only the gateway from the same signed image. Repeat readiness and search, release the lock and check the original SHA before resuming.

## Count sign-in attempts per visitor

The gateway allows 10 requests to `/api/auth` a minute from one address. Until these steps are done, it cannot tell visitors apart and all of Testing shares that allowance. The gateway log then says `GATEWAY_TRUSTED_PEERS is empty`.

1. Prepare as in step 1 above, take the lock, and keep copies of the two files and of `.env`. Copy the reviewed `compose.dev.yml` and `nginx/testing.conf` into the stack directory with the same owner and mode.
2. Read the subnet with `docker network inspect roomscanner-feature-testing_edge --format '{{(index .IPAM.Config 0).Subnet}}'`. Only nginx, web and the gateway may be on that network. Set `GATEWAY_TRUSTED_PEERS` in `.env` to that subnet.
3. Run Compose as in step 3 above: `up -d --no-deps --no-build --pull never --force-recreate api-gateway nginx`. A reload is not enough, because the containers keep the old file and settings.
4. Check that the warning is gone from the new gateway log. From two devices on different networks, through the tester hostname, send sign-in attempts with a made-up account. The first device gets 429 on its eleventh attempt within a minute, and the second still gets an ordinary refusal.
5. Release the lock, run `--current`, and start both timers after it prints the SHA from before.

To undo it, restore the copies and repeat step 3.

## Health versus feature acceptance

The rollback gate checks exact matching runtime image IDs, all six private service readiness endpoints, Kafka bootstrap and data container state, gateway readiness, current Eureka registrations (the same container ID, hostname and private app IP observed for readiness, plus its enabled service port, not a stale UP lease), RoomScanner HTML, and /healthz. For each new signed candidate, including a zero-image runtime candidate, the rollback gate also requires the seeded Tokyo Bay Hotel ID and name through the browser-facing Nginx route. A 503, empty page or unrelated 200 cannot activate it. Old non-fixture revisions may still be rolled back to. Testing opts in to the fixture Docker target only in main validation; PR and tagged release builds use the normal service image. The JP/KR catalogue answers in process rather than contacting a partner Kafka broker. Internal VM6 Kafka remains real; unavailable partner markets do not gain synthetic inventory. Install this version of the VM6 apply script via the existing operator procedure to enable the new rollback gate. Sign-off for a synthetic release requires a separately reviewed fixture with expected catalogue results and verification across Search -> Checkout -> same order in Trips; signed-in tester access via Cloudflare and performance at 2 GiB are separate live checks.

## Testing artifact retention

Install the matching guest `apply.py` and `testing_transport.py` together. Install `roomscanner-retain.service` and `roomscanner-retain.timer` in `/etc/systemd/system`, then run `systemctl daemon-reload` and `systemctl enable --now roomscanner-retain.timer`. Read `journalctl -u roomscanner-retain.service` for clean-up results. To preview, run the service's command as the deployment account with `--retain preview` in place of `--retain apply`.

- A successful deployment records the preceding release under `previous` in `active.json`, in the same write. An update that changes no images keeps the last release with different images there, and lists the revisions since it under `unchanged`. A replay or failed deployment changes nothing.
- Clean-up starts once two releases are recorded. It checks the manifest signature and signed base of every revision from the active release back to `previous`, and the running image IDs. It is deferred when both hold the same images, and while a deployment, an upload or a recovery journal is pending.
- Every ten minutes it removes the inbox bundle of every revision outside that chain and unused application CI and Testing tags. That includes a newer bundle that failed without leaving a recovery journal, so copy one you want to inspect. Images used by either release or by any container stay, including images a partial release inherited. Volumes are never pruned.
- The chain grows with each update that changes no images, usually by one manifest and signature, and starts again at the next image change. A missing or changed bundle in it stops clean-up and names the revision in the system journal. Nothing is deleted. Restore that bundle, or wait until image changes have replaced both recorded releases, and do not edit `active.json`.
- An upload stops if writing the next file would leave less than 2 GiB free.
- The previous release keeps the images needed for a manual image rollback. There is no rollback command, and replaying its old bundle is refused as stale. Databases and configuration are not covered.

## Scope, rollback and checks

The guest checks target identity, visibility, exact base revision, bundle signature and image provenance, then applies changed app units in place with no dependencies, build, pulls, pruning or deletion. Existing volumes remain intact. Last-known-good IDs are tagged locally to remain addressable. A failed update restores the original image IDs, and a failed rollback leaves a recovery journal rather than declaring success. On interrupted execution the next valid invocation reconciles the journal before starting a replacement. Image rollback is not data rollback: do not sign an automatic release with backwards-incompatible schema/data/config changes until a separate migration and backup/restore procedure is tested. Never run an unrelated Compose command that omits the release overlay while testing CI deployments; it can recreate containers on the pre-CD refs and trigger fail-closed drift detection.

## Time limits

An update that replaces all nine services takes about 15 minutes on the 2 GB guest. The handoff allows 15 minutes for the upload, which changes nothing on VM6 if it is late. It then allows 25 minutes for the update. After that it asks `apply.py` to roll back and allows 12 more. A rollback that has already started ignores that request and finishes. Each step outside waits longer than these three together. After a change to these limits, install the matching files together, with both timers stopped and no update running:

- On VM6: `apply.py`, `testing_transport.py`, `testing_ingress.py` and `roomscanner-testing-ingress@.service`.
- On the controller: `testing_transport.py`, `testing_poll.py` and `roomscanner-testing-poll.service`.

Run `systemctl daemon-reload` on both. If an upload or an update passes its limit, the journal of the ingress service on VM6 says so.

## Testing-only signer continuity

The default remains one verification key and unchanged signed delivery. If an
existing authorized controller signer is independently established as different
from the guest pin, a separately reviewed operator maintenance window may retain
historical verification without granting the retired signer new release authority.
This source is not an installer or permission to migrate trust.

Before enrollment, the Testing controller and guest owners and independent
reviewer must agree the distinct active/retired public identities, prove the
current settled receipt and exact signed rollback lineage using the original
trust, and independently record the complete accepted state bytes' SHA-256,
its active revision, and each accepted revision's manifest and signature SHA-256. Pause intake/retention, require no pending deployment or configuration
recovery, and preserve the existing target, verifier, signed pairs, accepted
receipt and rollback evidence. Do not reuse Production trust or accept previously
rejected candidate bytes as historical evidence.

The optional root-protected `retired_trust` target record has schema 1,
`active_key_sha256`, `retired_key_sha256` (exact protected public-file bytes),
`anchor_revision`, `accepted_state_sha256` (original accepted state bytes), and
`records` mapping every independently verified retained revision to its
`manifest_sha256` and `signature_sha256`. The retired public file has one fixed
name alongside the active verifier; there is no runtime discovery or trust-record
writer. Both public key identities must be distinct.
Initial commissioning is a separate mandatory operator step. The local-only
read-only `--retired-trust-preflight` selector takes the existing deployment
lock, requires an absent commissioning marker, the original reconciled accepted
anchor and complete historical record set, and no pending deployment,
configuration or incompatible rehearsal enrollment. It never writes a marker,
changes the receipt or submits a release; the existing transport cannot select it.
Keep ordinary intake/retention quiesced after preflight. Before atomically
installing the root-owned immutable commissioning record, the independent owner
must hold the same deployment lock and recheck that the original receipt,
complete signed pairs, exact protected policy and absence of pending work remain
unchanged. The record has one fixed name (`handoff-retired-commissioned.json`)
alongside the verifiers. It binds schema 1, `anchor_revision`, `accepted_state_sha256` and
`trust_policy_sha256` (SHA-256 of the complete `retired_trust` object, canonical
UTF-8 sorted-key compact JSON). The previous protected configuration must remain
recoverable until independent readback. Ordinary current, apply, replay and
retention refuse without the exact protected marker; a later checkpoint cannot
self-commission. At the anchor, the guest still requires the entire original state
and historical record set to match exactly. Subsequent new accepted releases may retain an
anchored historical suffix until it ages out. The guest rechecks that extant
accepted lineage before ordinary work; only its exact pinned historical pairs
can use the retired verifier. Ordinary candidate
and journal-replay signatures always use the active verifier, with no fallback.
An old record outside the extant lineage gives no authority. Do not edit or delete
signed bundles, journal or active receipt to enroll or retire trust. A missing or
changed pin, historical pair or lineage fails closed. Any eventual removal of
historical trust requires separate owner review after no retained rollback record
depends on it. Signed rehearsal admission remains active-signer-only for both its current
accepted baseline and candidate; `load_bundle` does not select historical trust.
If the active receipt still uses the retired signer, establish a separately
verified new active-signed ordinary checkpoint before rehearsal. An old
historical record is not a new rehearsal candidate. Complete independent review,
Testing-specific maintenance readback and rollback evidence before claiming
migration or restoring automatic delivery.

## Replay a failed update

The SSH response remains generic. The socket-activated guest service records only a fixed, allowlisted failure stage in its operator journal (for example, `bundle-validation`, `workload-verification`, or `rollback-verification`) or `unknown` for an older or unrecognized adapter. It never forwards captured adapter output. Intake failures have their own bounded stage labels. Use the reported stage to inspect the corresponding existing protected checks; it is not acceptance or permission to retry or alter a retained bundle. Install matching reviewed guest adapter and transport revisions through the existing operator maintenance process.

Use this when the poller reports a refused update for a commit whose bundle is already in the inbox. While the original signed bundle is in the inbox, only that bundle can finish the update. The poller cannot do it: a pending journal blocks its checkpoint read, and a CI re-run changes the manifest, which the guest refuses to swap in. A VM6 administrator approves and runs the replay.

1. On the controller, stop `roomscanner-testing-poll.timer` and let any running poll finish. If VM6 has `roomscanner-retain.timer`, stop it too, because that clean-up removes a failed bundle that left no journal. If the bundle is already gone and there is no `pending.json`, skip the replay and start both timers: the poller can send a new one. If `pending.json` exists without its bundle, stop and investigate.
2. On VM6, fix what made the update fail, such as an unhealthy dependency. Do not edit or delete the bundle, the journal (`pending.json`) or the checkpoint (`active.json`).
3. Replay with the same identity as the ingress service, because the deployment account only gets Docker access through that service:

   ```sh
   SHA=<full SHA of the failed update: next_revision in pending.json, or the newest inbox folder that is not the revision in active.json>
   sudo setpriv --reuid=roomscanner-deploy --regid=roomscanner-deploy --groups=docker \
     /usr/local/sbin/roomscanner-apply-testing \
     --source-sha "$SHA" --bundle "/var/lib/roomscanner-testing/inbox/$SHA"
   ```

   It checks the signature and every archive before it touches a container. If a journal remains, it restores and verifies the previous images first, then applies the update again.
4. Run the same `setpriv` command with only `--current`. It must print that SHA.
5. Start the timers again. The next poll reports `already on exact main`, or moves on to a newer commit.

If the signature or a checksum is refused, the bundle has changed. Nothing is updated and the journal stays. Keep the timers stopped and investigate. If the update itself is faulty, the replay restores the previous images again. Fix the fault with a new commit on main, which gets its own bundle. Once that commit is on main and `--current` prints the previous SHA, start the timers.

### Proposed rehearsal maintenance extension (not installed or authorized)

[ADR-006](../../../docs/decisions/ADR-006-testing-rollback-rehearsal.md) proposes a separate operator-approved rehearsal, not rollback of an accepted release. The proposed `rehearsal_caller.py` and `rehearsal_guest.py` adapter reuse the existing guest apply, signed material, lock and runtime verifier. The adapter compares exact matched inputs and orchestrates the reviewed durable ledger while preserving the accepted active identity. It refuses a replacement without all seven actual registry-client image changes under a common configuration and unchanged fixture profile. It never commissions a ledger or publishes an active candidate.

The proposed local maintenance selector on the existing apply interface requires the existing administrator to hand off the fixed root-only protected record through an inherited read-only descriptor; ordinary authenticated transport cannot select that operation or supply the record. Root-controlled enrollment fixes the two paths, the reviewed configuration revision/private fingerprint and the precommissioned ledger; the deployment identity gains no new privileges. Ordinary modes hold while either protected record exists or the ledger is missing, invalid or unresolved after enrollment. Both existing deployment and inbox locks protect the operator action. Existing engagement or Google OAuth configuration recovery markers block rehearsal; while a rehearsal is unresolved, ordinary engagement and Google configuration transitions remain blocked. If the separately reviewed Google workload overlay is already part of the installed configuration, its exact root-controlled file and rendered settings are included in the private configuration fingerprint; this does not enable or configure OAuth. The adapter checks the exact generated overlay and live Compose service configuration hashes, rechecks current application and fixture image identity, provenance and running state, and verifies controlled direct file mounts/content on running services; matching image IDs and on-disk configuration alone are insufficient. These checks fail closed on missing or unreadable evidence. Recovery also distinguishes the exact consumed transaction's intermediate candidate/baseline overlays and fixture from unrelated drift: the approved pair's effective configurations are independently rendered without changing the installed overlay, the observed application/fixture identities and hashes must match that pair, and only necessary scoped replacements plus the baseline overlay/fixture are restored. Already-correct applications and fixtures are not recreated solely because the transaction had persisted its candidate overlay. Each rehearsal-owned service update has a durable exact per-unit mutation marker before Compose is invoked; only the matching returned operation clears it. A stopped or not-yet-started matching baseline application/fixture is recoverable only with that decision's matching in-scope pending marker, approved image/provenance/configuration/mount checks, and no prior restart or OOM kill. A demonstrably absent selected application or fixture also requires its own pending unit marker; another unit's replacement or a matching candidate overlay is insufficient. Missing markers in older records provide no such authority. Unrelated supporting services must remain stable and initializers must have completed successfully. A known failed candidate is independently image-verified and may be replaced without treating its failed runtime as healthy. A full healthy-baseline verification settles any remaining unit marker but still requires explicit unsuccessful disposition after an interruption. An arbitrary overlay, stale container configuration or unapproved stopped unit stays held. Reconciliation does not publish or advance the ordinary deployment receipt. The existing transport protocol is unchanged and an enrolled, armed guest refuses an ordinary apply before replacement. A stored bundle and refusal do not mean activation. The separately reviewed [controller preparation](../../../infra/testing-cd/README.md#proposed-rehearsal-preparation-only-229388) holds the exact private signed candidate without submitting it. The existing approved transfer path must establish exact signed candidate material before any operator action. Controller hold settlement is separate from the guest's terminal disposition; neither automatic transfer nor hold disposal is included in this draft. Record publication/removal, module installation and ledger commissioning require the same protected maintenance boundary and independent acceptance; no installation or invocation instructions are authorized here. `test_rehearsal_caller.py` and `test_rehearsal_guest.py` exercise the draft with synthetic records, local ledger and mocked runtime only.

Run fixture tests with python3 scripts/deploy/testing/test_apply.py. These tests do not use the Docker daemon, VM, or GitHub. The reviewed PR still needs a disposable Compose integration rehearsal and the first exact-main deployment after merge. A protected staging-domain 200 must be verified with an allowed tester and a signed-out negative test before reporting it externally live.
