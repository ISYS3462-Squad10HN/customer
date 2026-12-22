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
health. A verified documentation-only push leaves the checkpoint unchanged:
the controller waits without downloading, signing or applying anything. Each
push revision validates independently, so a docs-only push cannot cancel
the preceding runtime run. That earlier run cannot deploy once it is no
longer the latest main; the next non-docs push can reuse its verified proof
and deliver outstanding component changes. Pending or failed checks never
deploy. The manual CI smoke is not a deployment.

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
5. Under #273, record a live green main push, a one-service change, a docs-only
   push that overtakes a runtime run without canceling it or moving the
   checkpoint, a failed runtime push followed by a docs-only no-op and a
   green non-docs recovery, health failure/rollback, and positive/negative
   Cloudflare Access. Retain signed bundles for recovery
   if the guest reports a pending journal. Image rollback is not database
   rollback; schema/data changes require separate compatibility, backup and
   restoration rehearsal, never silently promote a destructive migration.

Expired artifacts or a checkpoint outside a sparse proof chain fail closed.
Address the underlying failure and use a fresh reviewed **non-docs-only**
push to protected main. If fresh full-build evidence is required, temporarily
set `ROOMSCANNER_TESTING_FORCE_FULL='true'` before that push. A docs-only push
does not trigger force-full recovery even when the flag is set, and manual
dispatch cannot promote. Verify the signed guest checkpoint and unset the
flag after successful recovery; never advance the checkpoint by hand.
