# Automatic RoomScanner testing delivery

## Standalone provider on Testing

The existing signed Discovery **Testing** image supplies two separate processes. The
Discovery JVM uses only application classes and libraries. The provider JVM loads
the synthetic catalogue and booking listeners on the private data network, with
its own Kafka principal and no published port. Only the payout page below adds the ingress network. Production and local demo builds
do not compile the standalone provider. The source stays in `infra/testing-cd/provider`.

### One-time setup after independent review and merge

1. Use the reviewed main revision on the isolated Testing guest. Check the guest
   identity and confirm no pending rollout. Keep the controller idle during setup.
   Retain the previous root-owned adapter and private environment file for recovery.
2. Add a unique, locally generated `FIXTURE_PROVIDER_KAFKA_PASSWORD` to the existing
   protected stack environment file. Use at least 32 random alphanumeric characters.
   Keep the same value across deployments and never put it in the bundle.
3. Install the reviewed `infra/testing-cd/provider-fixture.sh` as a root-owned,
   read-only file in the stack's data directory. With Kafka running, use the
   existing Testing Compose project, its environment file and all four Compose files, including `compose.testing-ingress.yml`. Verify the separate nginx ingress before activation.
   Run `docker compose ... run --rm --no-deps -e FIXTURE_PROVIDER_KAFKA_PASSWORD --entrypoint bash kafka-init /bootstrap/provider-fixture.sh`
   with the fixture credential supplied in the private process environment.
   The script adds missing topics and ACLs and sets only the fixture login.
   Never use the production broker. Do not recreate the data services.
4. Install the reviewed `scripts/deploy/testing/apply.py` at the existing root-owned
   adapter path and resume the normal signed handoff. No VM-side image build or
   manual application start is needed. If the previous adapter already accepted
   the marked image, the next signed runtime update can activate it.

The adapter binds both processes to the same verified image ID, adds only GET
room routes via `ROOMSCANNER_TESTING_ROOMS=true` without replacing the active
gateway profile's routes. It checks Tokyo Bay search and rooms through the web
endpoint. It recreates a missing provider on partial updates and signed replays.
Documentation-only pushes leave the running stack alone. A failed first activation
removes the extra container and restores the previous Discovery and gateway
settings. Later failures restore the previous provider image. A rollback does
not rewind Kafka history. Booking state can only be rebuilt within topic retention.

Booking replies default to off. Set `FIXTURE_BOOKINGS=true` in the protected
Testing environment only for the separate booking rehearsal. The fixture login
needs read and write access to its compacted closure topic before activation.
Keep this topic across restarts. It preserves paid cancellations even when
the original requests expire. Use a single provider instance.

The signed fixture is a reader-only bridge: without a durable cutover marker it
keeps existing quote behavior and does not write one. After a separately
approved and verified cutover, both countries use the catalogue's USD rate
for new quotes. See the [history and rollback gate](provider/README.md#quote-currency-cutover).
This does not enable payment or partner traffic.

Event suggestions also default to off. Set `FIXTURE_EVENTS=true` in the same
protected file together with Event's own Kafka exchange, after the setup script
has created the two event topics.

The same container carries a synthetic PMS with its own login. It is off by
default and adds no second container. To add it, set a separate
`FIXTURE_PMS_KAFKA_PASSWORD` in the protected file, pass it to the setup script
with a second `-e FIXTURE_PMS_KAFKA_PASSWORD`, and set `DISCOVERY_CATALOGUE_PMS=true`.
Set `FIXTURE_PMS_BOOKINGS=true` together with Commerce's own PMS link.

The proposed PMS Part 5 requester exchanges can be tested with
`FIXTURE_PMS_RATINGS=true`. Before enabling it, provision the four Testing-only
topics and the separate `review` and `pms-fixture` ACLs using
[`pms-ratings-topics.sh`](pms-ratings-topics.sh) in the isolated Testing Kafka
init container. Set `ROOMSCANNER_TESTING_RATINGS_SETUP=approved-testing` and
provide the existing protected Testing `DATA_ADMIN_PASSWORD`. The setup creates
only the four named topics and scoped ACLs. Retention is one hour.

The stand-in answers partner summaries and reviews for synthetic shared
providers. It distinguishes missing sources, zero reviews and populated
summaries, and binds review cursors to the provider and source. The synthetic
Hanoi Offline Inn returns `RATING_UNAVAILABLE` for both operations. Other
providers use a stable ID-based selection for missing, zero and populated
source data. The
[proposed Part 5](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/05-rating-operations.md)
also defines the source-portal leg. That leg belongs to Review Service and is
not implemented by this PMS stand-in. Partner agreement and Production
activation remain separate.

Payout account setup is off by default. `FIXTURE_PAYOUTS=true` in the protected file starts a
page for one synthetic hotel owner at `/partner-fixture/payouts`, behind the same tester access
as the site. The adapter then also joins the container to the ingress network. The line must read
exactly `FIXTURE_PAYOUTS=true`. Install the reviewed `nginx/testing.conf` and run the setup script
again first. Commerce needs `COMMERCE_PAYOUT_ACCOUNTS_ENABLED=true` and these two addresses:

- `COMMERCE_PAYOUT_RETURN_URL`: the Testing origin with `/partner-fixture/payouts/return`
- `COMMERCE_PAYOUT_REFRESH_URL`: the Testing origin with `/partner-fixture/payouts/refresh`

Keep the switch off until Commerce has linked provider `0194e08c-8a21-7bd0-8c15-1e33cb4d1011`
to the approved sandbox account. Without that link, one click creates another account in Stripe.

Testers choose late, lost, repeated and refused replies by hotel, search phrase
or event name. The [tester guide](provider/README.md) lists every case.

Verify the booking listener reports ready when enabled and correlate synthetic requests with
their replies. The fixture cannot enable customer login, payment credentials or
the Commerce provider flag. Those require separate application acceptance.
Run `python3 scripts/deploy/testing/test_apply.py` on Linux and build the
`testing` target of `infra/docker/discovery.fixture.Dockerfile` for the fixture tests.

### Paired PP fixture mode (source prerequisite only)

The standalone fixture-process property `fixture.provider.mode` defaults to
`offline`. Its separate `paired` source guard excludes the PP catalogue,
bookings, event suggestions and payout fixture beans; contradictory PP-only
feature switches, including the USD quote-cutover initializer, fail startup.
PMS fixtures keep their existing independent setting and their own broker
identity. There is no fallback to PP fixtures in paired mode.

The current signed guest apply still manages the offline provider and checks the
synthetic Tokyo Bay results. This guard does not authorize a mode change in
Testing, alter Kafka permissions or process retained requests. Before a separate
reviewed cutover, CP and PP owners must agree the restricted authenticated
Testing connection, permitted exchange scope, maintenance window, mutually
exclusive responders and backlog disposition. The paired verification must
distinguish real PP records from prior fixture traffic. Restore and verify the
signed offline baseline before normal automated delivery resumes. Production and
public media delivery are separate.

Even a signed delivery with no new images probes the offline fixture, so it
cannot overlap a paired window. The booking fixture rebuilds its state from the
start of the retained request topics without a consumer group. Changing the
group ID alone does not isolate bookings from a previous window.

## Testing sign-in

The normal gateway needs the Identity routes from #395. Identity itself also needs
the registration stores and the session controller. Its readiness check alone
can pass while both routes return 404. The optional `.env.testing-identity` file
enables them only on the Testing stack. Other deployments and the Commerce demo
profile are unchanged.

### First activation after review and merge

1. Coordinate a maintenance window with the Testing operator. Check the signed
   revision, wait for an idle controller and take the existing deployment lock.
   Save the installed Compose files and protected environment for rollback.
   Keep the tester access policy in place.
2. Back up PostgreSQL. For a **fresh** install verify that the `identity`
   database has no application tables and that `identity_a` and `identity_b`
   do not exist. Create both databases owned by the existing `identity` role
   and revoke PUBLIC connect on both. As that role apply the reviewed
   `services/identity-service/src/main/resources/db/directory/V1__account_directory.sql`,
   then `V2__phone_change.sql` and `V3__migration_journal.sql` to `identity`, then shard V1 through V8
   in order to **each** new shard with psql error-stop and a transaction per database. From #97 on,
   Identity does not start without directory V3 and shard V8. Stop on a partial or
   existing layout and reconcile migration history with the Identity owner.
   Never reinitialize existing data or run the demo account helper on Testing.
   Sign-in needs more connections than the earlier limit of 24. Install the reviewed
   `compose.demo-memory.yml` and recreate `postgres` before Identity. The data
   volume stays. Every service loses its database for a moment.
3. In the protected project environment retain `IDENTITY_PASSWORD` and set
   `ROOMSCANNER_IDENTITY_SEALING_KEY` and `ROOMSCANNER_IDENTITY_ACCESS_KEY` to
   independent base64 values of 32 random bytes each. Preserve them on updates.
   Install [identity.env.example](identity.env.example) as `.env.testing-identity`
   beside the installed `compose.testing-ingress.yml`. Use the reviewed ingress
   file and [nginx configuration](../nginx/testing.conf). Restrict file access
   to the installer and deployment account. Never log rendered Compose values.
4. Follow the [gateway proxy rules](../api-gateway/CONTEXT.md) and verify the
   two actual proxy addresses before enabling traffic. Validate the existing
   four-file stack with `docker compose config --quiet`. Apply the new configuration
   with the signed images only. If the images already landed, reconcile the
   affected containers with the approved image overlay during maintenance.
   A documentation-only push does not recreate them.
5. Run the check below, then verify an activated test account by email and
   phone, reload, sign out and confirm a protected link requires sign-in.
   Verify separate client allowances through the real ingress. Mail delivery
   and SSO require their own setup. Release the lock and resume the controller.

The Identity environment template includes independent, default-off `TESTING_IDENTITY_MAIL_*` settings. Use only the approved Testing sender, DNS client name, HTTPS portal origin and STARTTLS relay configuration, not Production values. In the protected installed Identity file, include both optional SMTP credential lines only for an authenticated Testing relay; omit both otherwise. The same Testing HTTPS portal origin supplies customer avatar links when the profile is enabled, even if mail is off. The isolated stack does not gain a mail connection from these settings. A separately approved relay path and test-mailbox acceptance are prerequisites, and mail stays off without them. Keep activation/reset mail with the Identity outbox, not the shared Inbox, and do not log the link or secrets.

**Google sign-in (#20)** has its own `TESTING_IDENTITY_SSO_ENABLED` and `TESTING_IDENTITY_GOOGLE_*` settings, off by default. Before you turn it on:

1. Use the Testing client. Its redirect address is `https://test-roomscanner.itsb1n.id.vn/sign-in/complete`, the same text in Google and in `TESTING_IDENTITY_GOOGLE_REDIRECT_URI`. Put the client ID and secret only in the protected project environment.
2. Prepare and accept the separate [Google-only Testing relay](google-oauth-egress.md). Identity exchanges Google's code at its token service on port 443. Keep the VM isolated and TLS end to end; do not enable the separate Identity or Web switch without this path.
3. Add every tester's Google account as a test user in Google. Others cannot sign in while the app is in testing there.

The button has its own switch, off by default. Turn Google on in this order:

1. After accepting the restricted provider path, set `TESTING_IDENTITY_SSO_ENABLED=true` and use the reviewed [Google configuration-only apply](google-oauth-egress.md#signed-testing-integration) to recreate Identity. `/api/auth/sso/google/authorization` must answer 302 through the real ingress. This does not prove that Identity can reach Google, so verify the restricted way out separately.
2. Set the repository variable `ROOMSCANNER_TESTING_GOOGLE_SIGN_IN` to `true` and deploy a new signed Testing web build. Normal releases ignore this variable.
3. Check a new and a returning customer, refresh, sign-out and a protected page. If one fails, turn Google off again.

Turn Google off in the opposite order, so that no customer sees a button that does not work. First delete the variable, and deploy a new signed Testing web build or the last approved one without the button. Then set `TESTING_IDENTITY_SSO_ENABLED=false` and use the reviewed [Google configuration-only action](google-oauth-egress.md#signed-testing-integration). Google customers have no password, so they cannot sign in until it is on again. When you turn off all sign-in, turn off Google in the same change: Identity does not start with Google on and sign-in off.

For rollback, restore the previous installed configuration and approved image
set together. Recheck the signed checkpoint and search. Preserve the keys and
databases for recovery. Do not delete accounts or roll back schema in place.

### Session route check

Run on Testing after readiness. Empty JSON must reach Identity validation.
This check never submits a password and cannot prove a successful login.

```bash
set -eu
reply=$(mktemp)
trap 'rm -f "$reply"' EXIT
status=$(curl -sS --max-time 15 -o "$reply" -w '%{http_code}' \
  -H 'Content-Type: application/json' --data '{}' \
  http://127.0.0.1:3000/api/auth/sessions)
test "$status" = 400
jq -e '.code == "VALIDATION_FAILED" and any(.details[]; .field == "password")' "$reply"
```

### Later Identity migrations

The controller installs a merged Identity image but applies no migrations.
Before merging a change that needs new migrations, back up PostgreSQL and apply
them on Testing as in step 2. The version that is still running must work with
them.

From #97 on, Identity with registration enabled does not start if a database
answers without a migration it needs. The guest script then restores the images
that were running, and Testing stays on that revision. Apply the migration, then
[replay the update](../../scripts/deploy/testing/README.md#replay-a-failed-update).
This only limits the damage. The version before #97 has no such check, and a
database that does not answer at the start is not checked.

The account moves of #97 need directory V3 and shard V7 on both shards. The
avatar of #102 needs shard V8 on both shards. The versions before them work with
these files.

## Testing payments and partner links

Commerce runs without payments or partner links on Testing until these settings are
installed. The two files hold names and references only. The values stay in the
protected project `.env`.

| File | Install as | Turns on |
| --- | --- | --- |
| [commerce.env.example](commerce.env.example) | `.env.testing-commerce` | Commerce: Stripe test mode, Provider Portal and PMS links, payout setup |
| [gateway.env.example](gateway.env.example) | `.env.testing-gateway` | Gateway: the signed-in Commerce routes |

Install in this order, in the same maintenance window as the other Testing changes:

1. Install the guest script that lets the gateway use `cache-identity` before the
   new `compose.testing-ingress.yml`. The older script refuses that network and
   stops every rollout.
2. Wait until sign-in works, because every Commerce route needs a session.
3. Check that Commerce can reach Stripe. With the `commerce` profile it asks Stripe
   for its account at startup and does not start without an answer. Testing has no
   route to the internet, so this needs the Stripe relay first.
4. Set these in `.env`, with separate random values for the four secrets below:
   - `STRIPE_SECRET_KEY` and `STRIPE_PUBLISHABLE_KEY`, test mode only. Commerce
     refuses a live key.
   - `GATEWAY_COMMERCE_SECRET`, `COMMERCE_WEBHOOK_SECRET` and
     `GATEWAY_REDIS_PASSWORD`. `ROOMSCANNER_IDENTITY_ACCESS_KEY` is already set for
     sign-in: keep it. No Stripe webhook reaches Testing, but Commerce needs the
     webhook secret to start.
   - `STRIPE_RELAY_ADDRESS`, the relay's address on the Testing VM. Without it
     Commerce cannot reach Stripe. The relay passes encrypted bytes and never sees the key.
   - `TESTING_PUBLIC_ORIGIN`, the public `https` address without a final slash.
   - `TESTING_COMMERCE_PROFILES=local,commerce`.
5. Install both files, readable only by root. Recreate `redis-identity`, then
   Commerce and the gateway. Restarting `redis-identity` keeps its sessions.
6. Check that all services are ready, then sign in and open Trips.

Keep `COMMERCE_PAYOUT_ACCOUNTS_ENABLED=false` until the fixture provider is linked
to the existing test hotel. Otherwise the first click creates a new Stripe account.

To undo it, remove both files, set `TESTING_COMMERCE_PROFILES=local`, remove `STRIPE_RELAY_ADDRESS` and recreate
the gateway and Commerce. The Commerce database is then marked for payments. Keep
it, and do not start the fixture profile on it.

## Signed delivery

This is the testing-only part of #208 and includes #230 main validation. Prod
tags, manual rollout, credentials, network and tunnel are unchanged.

When enabled on protected main, CI chooses the last green proof-bearing
ancestor, not the last push, and runs the existing path-sensitive CI planner.
Only changed app images are built and scanned. First build, invalid/missing
ancestor or explicit recovery does a full build. The public workflow emits
only existing CI artifact types and non-private workflow job metadata.
The controller journal records a fixed refusal stage (argument/audit setup,
credential provisioning, workflow/source proof, artifact selection/download/digest,
verification, signing, or transport/current confirmation) in addition to the
existing generic result. The stage is advisory only; no exception text, credential,
child output or signed storage URL is forwarded. An existing operator may use this
to locate the next protected check. It is not a delivery receipt or a permission to
bypass it. Update the external pull controller only through its existing reviewed
maintenance boundary and only when Testing is already on latest main.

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

### Proposed rehearsal preparation only (#229/#388)

This is the controller half of [ADR-006](../../docs/decisions/ADR-006-testing-rollback-rehearsal.md), for source review only. It does not authorize installation, a transfer, rehearsal or disposal of any hold. The current delivery account, key, signed protected-main CI proof and SSH operations remain unchanged.

The proposal uses the existing root-owned `poll.env` to select `ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY=true` for one reviewed maintenance invocation, with the ordinary timer stopped and idle. Absent or `false` is the normal delivery mode; an invalid value refuses. With the existing controller lock and credentials, preparation queries the accepted revision and verifies the usual exact-main source and artifact chain. It requires an active (not bootstrap) baseline and candidate artifacts for all seven registry clients. The guest still has to establish the exact baseline manifest, all actual changed image IDs and the common compatible configuration. Artifact selection alone does not prove actual replacement.

Preparation writes a separate hold in the existing private controller StateDirectory before signing or materializing the candidate. It retains the signed bundle and nonsecret proof identities locally, never calling ordinary transport submission. `prepared.json` records the exact candidate/base, manifest and signature SHA-256, and selected artifact identities once the retained bytes have been synchronized. A successful preparation is not a deployment receipt; the accepted guest revision remains unchanged. Neither normal polling nor another preparation can proceed while a complete, partial or unknown hold exists. No automatic path replaces, retries, deletes or disposes of that hold. An interrupted or uncertain result stays held.

If preparation stopped before retaining any signed candidate, an empty hold still requires a separate owner-approved disposition. The authorized operator and independent reviewer must establish that no complete or partial candidate was retained or transferred and no guest enactment occurred, record the empty outcome, and approve settlement under the existing private maintenance boundary. An incomplete or uncertain record is not an empty hold; preserve the hold and its evidence. The poller never clears it or retries automatically.

For the guest configuration-hash boundary, hosted CI must actually create and inspect a disposable, non-networked Compose 5.8.1 fixture with required/optional service `env_file`, and prove that `config --hash '*'` matches fresh container labels and detects altered env-file values. The upstream [Compose fix](https://github.com/docker/compose/pull/14002) addresses the earlier unresolved-environment divergence. Before considering installation, record the approved installed Compose compatibility separately; never assume the hosted result proves the guest version or upgrade a live daemon from this review. Unknown or mismatched effective service hashes stay held under the existing runtime guard, never bypassed.

The prepared record is neither operator approval nor guest verification. A separately reviewed handoff must establish the protected guest request/disposition, exact-pair and all-seven checks before any transfer; no new transfer, signer or intake authority is provided here. Reverify freshness and the exact retained bytes before the operator chooses the candidate. Do not disable the preparation setting, resume the timer or release the controller hold until the existing authorized operator has separately reconciled the guest-side terminal/disposition (or a verified absence of guest enactment), and reviewed how to retain the record and resume ordinary delivery. If authority or state is uncertain, keep both sides held. Actual signed Testing evidence and the #389 decision remain open; #477 is still deferred.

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

## Isolated Testing activation mail sink (#508)

The optional sink accepts only the synthetic `roomscanner-508-checkout@example.invalid`
activation message over STARTTLS. It checks the envelope, headers and Testing
activation link before retaining the token. The single mode-0600 record at
`/run/rs508-mail/activation` expires after 15 minutes and is removed when the
service stops. The sink has no external relay or outbound mail capability.
Never enable this sink for real addresses or in Production.

After independent review, install the three rs508-mail service/firewall files and
mail-sink.py from the same reviewed revision. Create the dedicated system user
`rs508-mail` without a login shell. Install the script root-owned at
`/usr/local/libexec/rs508-mail.py` and mail-ready.py at
`/usr/local/libexec/rs508-mail-ready.py`. Install the firewall unit and sink unit under
`/etc/systemd/system`. Put `rs508-mail.nft` at
`/etc/roomscanner-testing/rs508-mail/firewall.nft`. Verify the private subnet
172.31.250.0/29 is unused. Create a private CA and a server certificate with
IP SAN 172.31.250.1. Store the server certificate and private key in that
directory as server.crt and server.key, with the key readable only by root.
Import only the CA certificate into a copy of the deployed Identity JVM's
default truststore, using PKCS12 and the public password changeit. Install the
result as root-owned `data/rs508-mail-ca.p12` with mode 0644 in the Testing
stack. Keep the CA private key off the guest after signing. The deployment
adapter requires a canonical, single-link, root-owned truststore with mode 0644
or 0444 under root-controlled directories.

1. With the controller idle and deployment lock held, back up the installed
   overlay and Identity environment. Merge `rs508-mail.compose.yml` into the
   Testing ingress overlay, preserving the existing Identity networks and
   volumes. Keep `roomscanner.identity.mail.enabled=false` during this step.
2. Validate Compose with the signed image overlay and start the mail firewall.
   Recreate only Identity with mail disabled to establish the isolated network.
   Start the sink once the network exists.
3. Run `/usr/bin/python3 -IB /usr/local/libexec/rs508-mail-ready.py` as root.
   It verifies the private network, Identity-only membership, read-only mount,
   active firewall and sink, and Identity's inspected launcher and JVM settings.
   The launcher must match the service Dockerfiles' direct non-root Java launch
   with no additional arguments. The mounted PKCS12 must trust the exact CA used
   by the STARTTLS probe, which also checks rejection of another recipient.
   Stop if any check fails.
4. Configure the optional `roomscanner.identity.mail` properties in
   .env.testing-identity with host 172.31.250.1, port 1587, client-hostname
   testing.roomscanner.invalid, from roomscanner@example.invalid, portal-origin
   https://test-roomscanner.itsb1n.id.vn and enabled true. Validate Compose and
   recreate only Identity using its signed image. Verify a synthetic activation
   through the public application.
5. Release the deployment lock and run the normal `--current` check. Roll back
   by restoring the previous overlay and Identity environment, recreating Identity,
   then stopping the sink and firewall. Preserve account records and the public
   truststore until no running container references it. Keep the normal
   deployment controller and signed images in place throughout.

Run `python3 -B infra/testing-cd/test_mail_sink.py` for deterministic SMTP,
retention and setup-readiness checks. These tests do not establish live delivery.
## Private Event suggestion delivery

The [private engagement runbook](private-engagement.md) covers the optional
Testing-only mutual TLS overlay, revocation reader and synthetic Seoul check.
## Private engagement handoff

See the [Testing handoff runbook](engagement-handoff.md) before enabling Event
or Inbox session adapters. The gateway change alone does not activate delivery.

## Authenticated PMS verification

See [Testing PMS booking verification](partner-journeys.md) for the opt-in customer API route and rollback.
