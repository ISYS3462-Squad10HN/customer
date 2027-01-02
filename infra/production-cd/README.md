# Automatic production delivery

**Not in use.** The approval workflow does not start, and the controller and the server command refuse every run before they read any key, setting or request. No file, variable or release can switch them on. The team accepted [ADR-004](../../docs/decisions/ADR-004-automatic-production-delivery.md), but switching this on takes another reviewed code change, after both signed-in checks have passed on Production. Until then every rollout needs the approval in [the bootstrap guide](../../scripts/release/PRODUCTION-BOOTSTRAP.md), and the timer stays off. The rest of this guide describes the intended controller. The public authenticated check has source and fixture tests only; its live acceptance and the private artifact transfer are outstanding. Do not enable delivery until both meet ADR-004.

Publish a stable release `COMPONENT/vX.Y.Z`, then have someone else approve it once in GitHub. Everything after that is automatic. Every two minutes the production controller compares the highest published version of each service with the version on each server, and deploys the approved ones that are behind.

## What happens to a release

1. `release.yml` checks that the commit is on protected `main`, builds a new image from it, runs that service's CI and image scan, and publishes and attests the image. Testing runs its own build of `main`, so nothing here proves that Testing ran this commit or this image. [`production-approval.yml`](../../.github/workflows/production-approval.yml) then shows the commit, digest, compatibility line, build attempt and publishers on the page of its run, and waits for a reviewer of the `production` environment. After the approval it checks that nothing of this changed, signs the approval for this exact service, version, commit and digest. An independently authorized reader must obtain the registry image and deployment evidence only through the agreed private artifact boundary; permitted non-secret tag, source, digest and attestation metadata remain public. The approval workflow does not export an image or deployment evidence archive. The controller now refuses public archive retrieval and requires an independently authorized private candidate provider. The provider is deliberately uncommissioned, and the controller stays switched off; commission the actual private handoff separately without a public archive fallback. Demonstrate private transfer before activation. No broader artifact visibility is authorized without explicit team agreement.
2. The release notes must contain the line `Compatibility: rolling-compatible`, once. It says that this version works with the running versions of the other services.
3. The [controller](../../scripts/release/production_poll.py) must obtain the exact image and signed approval through the authorized private handoff before delivery. The approval must come from a successful run of the approval workflow on `main`. The release commit must be on protected `main` and include the commit that is deployed now.
4. The controller signs a request for one service on one server and sends it over SSH. The controller opens every connection, so no port is forwarded and no public port is added.
5. The [server](../../scripts/deploy/production/apply.py) trusts none of that. Before it changes anything, it checks:
   - the signature, and that the request is for this server and a newer version;
   - GitHub's signature on the approval, offline, that it is less than one day old, that it names this service, version, commit and digest, that the approver did not publish the release, and that the first attempt of the named run signed it;
   - the settings in `.env.vm`, with the same check as `deploy.sh`;
   - the running build: attested, running from its recorded digest, healthy, connected to the other services, and passing the smoke test;
   - GitHub's attestation of the new digest, offline, with `verify-image.sh` and the trust root on the server;
   - the hash of every image part against the attested manifest;
   - that the services it depends on accept connections.
6. It checks the running build again, then replaces that one container by exact digest. The service is down while it restarts.
7. The new version must be healthy, registered with the other services (the web app must reach the gateway), running from the attested digest and passing the local authenticated smoke test. If the local post-check fails, the server restores the previous verified digest automatically. If the public customer-facing post-check fails, stop all releases, alert the operator and require an explicit rollback decision instead of automatically rolling back on that failure alone.
8. After any rollback, both authenticated checks must pass to verify recovery. Until then, the controller deploys nothing to any server. A failed or unverified rollback leaves delivery halted.

The smoke test is the server's `production-probes/release-smoke` script. It follows the contract in [the bootstrap guide](../../scripts/release/PRODUCTION-BOOTSTRAP.md) and signs in with a test account each time, as ADR-004 requires. It writes nothing except that account's session, which it ends. The server only runs the script whose hash is in `target.json`, and checks that the same container is still running afterwards. The separate customer-facing authenticated journey through the public portal is also mandatory before deployment, after deployment and after rollback. Either pre-check failing prevents deployment. The controller also checks the public prerequisite before downloading the approved candidate, so an unavailable portal cannot cause repeated image downloads. This does not replace the public check immediately before each replacement.

A release that needs a changed setting, Compose file or login on the server is never rolling-compatible, because only the image is replaced. [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389) is an example: its images and settings have to change together, in a reviewed order, with a rollback for both. Do not give such a release the compatibility line, and do not approve it.

Services deploy one at a time in this order: registry, backend services, gateway, web. Identity and Review run on two servers. The second server is only updated after the first one succeeds.

## Edge cases

| Case | Result |
|---|---|
| Several services release together | Each deploys in order. A release refused by the controller before an apply request does not block unrelated releases, unless another safety check stops them. A failed apply request holds all releases pending verified recovery. |
| A server refuses an apply request | Hold all further releases; the response may be lost, or the server may have refused an already unhealthy baseline. The saved revision and public sign-in cannot prove local health. Follow the authorized recovery procedure before clearing the hold. |
| Nobody has approved the release, or the approval was rejected | The controller waits, and the other services continue. To approve a rejected release after all, start its approval workflow again as described under the limits. |
| The approval is older than one day, is for another version or digest, or was not signed by the approval workflow on `main` | Refused before the image is loaded. Start the approval workflow again to ask again. |
| The approver drafted or published the release, or started its latest build | The approval workflow fails without signing anything, and a server refuses such an approval too. |
| The notes, the image or the build attempt change while the release waits for approval | The approval workflow fails without signing anything. |
| Someone re-runs the approval workflow instead of starting it again | It fails, because GitHub lists old approvals together with new ones. |
| The release notes have no `rolling-compatible` line | The approval workflow fails before it asks anyone. |
| The `production` environment is missing, has no named reviewers, allows self-review or lets administrators bypass it | The approval workflow fails without signing anything. |
| The release notes have no compatibility line, or say `coordinated` | Refused. People roll it out by hand in a reviewed order. A newer release cannot skip over it. |
| A service succeeds on its first server and fails on the second | If the second server switched, its existing recovery rule restores the previous digest. Verify recovery before clearing the hold. No other service deploys until both run the same version again. |
| The new version is healthy but fails the local authenticated post-check | Automatically rolled back, like an unhealthy version; recovery requires both checks. |
| The public customer-facing check fails | Before deployment, refuse. After deployment, halt all releases, alert the operator and require an explicit rollback decision. After rollback, remain halted until both checks verify recovery. |
| The smoke script is missing or is not the reviewed one | Refused. |
| An alert cannot be sent | The check fails, and the next check sends it again. |
| A release arrives during a deployment | The next check deploys it. |
| Two checks overlap | The second one waits for the next tick. Each server also refuses a second request while one is running. |
| The release build or its verification is running, or has not started | The controller waits. A failed build is refused until it is re-run or a newer release is published. |
| Draft, pre-release or unknown tag | Ignored. A pre-release that is later marked stable has no build, so it never deploys. Publish a new version instead. |
| The newest release is deleted, or an older one is published | Nothing changes. A server never moves to a lower version. |
| Changed request, image, manifest or attestation, or a request for another server | Refused before the image is loaded. |
| The release commit does not include the deployed commit | Refused. Publish a release from a later commit on `main`. |
| GitHub is down or limits requests | Nothing changes. The next check tries again. |
| The connection drops or stalls during the upload | The server gives up after 15 minutes. The controller retains the hold because it cannot prove the outcome; verify recovery before resuming. |
| A server cannot be reached | Nothing deploys to any server, because it might be stopped after a failed rollback. |
| A server stops answering during a deployment | The controller gives up after 45 minutes. Held checks can reconcile the existing guest operation but cannot authorize another release. |
| A restart in the middle of a deployment | The existing guest recovery settles the previously authorized operation. The controller's durable hold remains until the operator verifies the outcome. |
| A restart in the middle of a rollback | The server stops, as after a failed rollback, because nobody knows whether the rollback worked. |
| The disk is nearly full | Refused before the image is loaded. |
| The new version is unhealthy | Rolled back. The same version is not tried again, so a broken release cannot restart production every two minutes. Publish a newer release. |
| The service is already unhealthy, or is not running its recorded build | Refused, because there would be no verified build to roll back to. Recover it by hand first. |
| A service that it depends on is down | Refused. If the apply request has already been sent, other releases remain held until recovery is verified. |
| The rollback is unhealthy, cannot start, or cannot be verified | The server stops and nothing deploys anywhere until a person clears it. A restart does not clear it. |

## Not covered

- **Database changes are not rolled back.** A migration must keep working with the previous version. Remove or rename columns in a later release than the one that stops using them.
- **Compose files and `.env.vm` are not updated.** A release that needs a new variable, port or mount runs with the old settings. Update them on the server before you publish it.
- **An approval counts for one day.** After that, start the approval workflow by hand on `main` with the ID of the release run, and have it approved again. GitHub does not let the person who starts it approve it, so the publisher starts it and someone else approves. Do not re-run the old one. A release that waits longer than a day, for example for Testing, needs this too, and no alert says so.
- **Releases from before the approval workflow was switched on never ask for approval.** The controller lists them as waiting, which sends no alert. Start the approval workflow by hand for them.
- **The smoke test proves only what its script does.** The script from [#448](https://github.com/ISYS3462-Squad10HN/customer/pull/448) signs in and reads a profile. It does not notice a broken feature in another service that still reports healthy. Nothing deploys without a reviewed script.
- **The customer-facing check still needs live acceptance.** The controller uses [the public check](../../scripts/release/production_public_smoke.py) through the reviewed public HTTPS origin. Test it independently before activation; the local smoke cannot substitute.
- **Without sign-in, nothing deploys automatically.** The first version with sign-in has to be rolled out by hand under the [separately authorized one-time bootstrap](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8244283518). Reviewed account-free checks apply only to that exception, not automatic delivery acceptance.
- **The compatibility line is a promise.** Nothing checks that it is true.
- **An alert needs a working controller.** If the controller itself is down, nobody is told.
- **The stop only binds automatic deployments.** `deploy.sh` still works by hand, so that a person can repair a server. The two cannot replace the same service at the same time, because they share its lock.
- **The controller holds both the GitHub token and the keys to the servers.** Each server still refuses an image that `release.yml` did not attest for that tag, commit and exact approved digest, or that lacks independent approval. Stable releases rebuild from tagged protected `main`, with fresh component CI and scanning; exact Testing-digest reuse is only for future canary promotion under #300, not stable-release approval. The server cannot check that the commit is on `main` or includes the deployed one. Only the controller does that.
- **The approval is as strong as the environment's settings.** An administrator of this repository can change its reviewers.

## Installation

GitHub, before the approval workflow is switched on, because GitHub creates a missing environment without protection:

1. In the repository settings, create the environment `production`. Add the people that ADR-004 names as required reviewers, not a team, allow only the branch `main`, and turn off "Allow administrators to bypass configured protection rules".
2. Turn on "Prevent self-review". The workflow does not sign without it.

Controller, with its own keys. Never reuse a Testing key.

1. Copy `production_poll.py`, `production_public_smoke.py` and `testing_poll.py` from reviewed `main` to `/usr/local/lib/roomscanner-production-cd/`, owned by root.
2. Create the system user `roomscanner-production-poll`, without a login shell, Docker or sudo.
3. In `/etc/roomscanner-production-controller/` (mode 0750, group `roomscanner-production-poll`), put `github-read-token` (a GitHub App token with Contents and Actions read, refreshed by its own timer), `production-signing-key`, `alert-url` (a Discord webhook that the operator reads), and `ssh_config` with its `known_hosts` and transport key. Keep the token, signing key and webhook address owned by root with mode 0600, because systemd passes them on. The poll user needs to read `ssh_config` and `known_hosts`, and must own the transport key with mode 0600.
   For the public check, prepare `public-smoke-account.json` as another private root-owned credential only after separate approval of the dedicated account and any Cloudflare Access credentials. It contains the exact reviewed public HTTPS `origin` (no path or query), `email`, `password` and `customerId`, optionally both `accessClientId` and `accessClientSecret`. Never include these values in logs or artifacts. The check identifies itself as the RoomScanner Production smoke client, does not follow redirects or use environment proxies, and requires the existing portal/Access protections to permit the explicitly authorized check. A refusal by those protections fails the check. The client identifier is not authorization. Establish and approve the dedicated monitoring account and its access under the existing edge policy, and record successful authenticated public and local checks under #207 before activation. Do not weaken Access, allow anonymous monitoring, or treat the identifier as proof of identity. Before switching on the controller, the authorized operator can independently run the reviewed `production_public_smoke.py --account` command with that private account file; this runs the check only, not a deployment.
4. In `ssh_config`, define `roomscanner-production-backend-a`, `-backend-b`, `-infra` and `-web`. Pin each host key, and set `BatchMode yes`, `IdentitiesOnly yes`, `StrictHostKeyChecking yes`, `ConnectTimeout 10`, `ServerAliveInterval 15` and `ClearAllForwardings yes`.
5. Install both units. Leave the timer disabled until [a rollback is verified](#before-the-timer-is-enabled).

Each server:

1. Install `apply.py` as `/usr/local/sbin/roomscanner-apply-production`, mode 0755, owned by root. Create `/var/lib/roomscanner-production`, mode 0700.
2. Put a checkout of reviewed `main` in a root-owned folder. The server uses its `scripts/release/verify-image.sh` and `scripts/release/deploy.sh`.
3. Check that `production-trust/roots.jsonl` and `production-evidence/` exist in the deployment root, as described in [the release guide](../../scripts/release/CONTEXT.md). They, `.env.vm` and `vm-role` must be owned by root, because the scripts only accept files owned by the user who runs them. Run `deploy.sh` as root on this server too. Docker must use the containerd image store, on the same disk as `/var/lib`, because the free space check looks there.
4. Create the user `roomscanner-production-ingest` with the shell `/bin/sh` and no password. A `nologin` shell would also block the forced command. Allow it one command in sudoers: `roomscanner-production-ingest ALL=(root) NOPASSWD: /usr/local/sbin/roomscanner-apply-production ""`.
5. In a root-owned `authorized_keys`, add the controller's transport key with `restrict,command="/usr/bin/sudo -n /usr/local/sbin/roomscanner-apply-production"`.
6. Put the public signing key at `/etc/roomscanner-production/handoff.pub`. Install the reviewed smoke script and its test account as [the bootstrap guide](../../scripts/release/PRODUCTION-BOOTSTRAP.md) describes, owned by root. Then create `/etc/roomscanner-production/target.json`:

   ```json
   {
     "role": "web",
     "machine_id": "contents of /etc/machine-id",
     "root": "/opt/roomscanner",
     "source": "/opt/roomscanner-production-source",
     "registry": "http://REGISTRY_ADDRESS:8761",
     "smoke": {"sha256": "hash of the reviewed release-smoke script", "scope": "its reviewed scope label"},
     "dependencies": {"web": ["GATEWAY_ADDRESS:8080"]},
     "compose_files": {"web": ["/opt/roomscanner/source/infra/compose.dev.yml", "..."]}
   }
   ```

   `dependencies` lists, for each service, the addresses that must accept a connection before it is replaced. `compose_files` lists the Compose files that its running container was started with, without the generated image file.
7. Check that `deployed/COMPONENT.json` exists for each service. For a service without one, write the version, commit, image and digest that run now. The first deployment verifies this record against GitHub's attestation and the running container, so a wrong record is refused.

## Before the timer is enabled

A reviewed change switches the code on first. The timer does not start until `/etc/roomscanner-production-controller/rollback-verified` exists. The controller itself also refuses an ordinary invocation without that existing nonempty protected regular record, or while any rehearsal record remains present or cannot be inspected, including a manual service start. The existing configuration path and records must be root-controlled, with no group/world write access or aliases. The one-shot `--only` invocation requires a readable, regular operator rehearsal record containing exactly the existing `ONLY=--only=COMPONENT` selection for a service running on a single server. If the record cannot be read by the controller through its existing approved authority, that invocation is refused; the operator must resolve the record handoff before rehearsal, not broaden credential access. The controller rechecks the selected scope under its existing state lock before cleanup or delivery; a changed or unusable selection holds the invocation. The authorized operator must quiesce and serialize the controller before changing either record; a read-only recheck cannot prevent a later root change. These checks neither create the records nor establish the actual rollback evidence. Create the verified rollback record only after a real rollback worked:

1. Send `current` to each server.
2. Choose a service that runs on one server and has a release waiting. On the controller, write `ONLY=--only=COMPONENT` to `/etc/roomscanner-production-controller/rehearsal`, so that no other service deploys.
3. On that server, create `/var/lib/roomscanner-production/rehearse-rollback`.
4. Start `roomscanner-production-poll.service` once. The new version starts and passes its checks. The server then treats it as failed, restores the previous digest and verifies it. The file on the server is used once.
5. Confirm that the previous version is running and that `current` reports the new one as failed.
6. Follow the [held recovery procedure](#look-into-a-failure): positively verify the previous digest and expected revision, readiness and dependent services, and both authenticated checks. Only after the authorized operator records that evidence and clears the public hold, clear the failed version and applicable refusal record as part of the approved rehearsal. Start the service again and confirm that the release stays.
7. Delete the `rehearsal` file. Create `rollback-verified` with the date and the release in it, then enable the timer. The other waiting releases deploy at the first check.

## Stop everything

Run `systemctl disable --now roomscanner-production-poll.timer` and `systemctl stop roomscanner-production-poll.service` on the controller. A server that is replacing a service finishes that one, or rolls it back.

## Look into a failure

The operator gets one message when something needs attention, one when the problem changes and one when it is over. ADR-004 names that person. A failed apply request or an unsuccessful or interrupted public post-check leaves the controller held. Even if the guest reports the expected saved revision and public sign-in works, that is not positive proof of its running digest, readiness or local authenticated journey. The guest continues to use its existing automatic rollback on a failed replacement. The `public-smoke.halted` state-file records the role, component, prior version/commit and candidate version/commit/digest. The controller writes it durably before any replacement request; if it cannot do so, no request is sent. A missing or incomplete recovery record never establishes a deployment outcome.

`journalctl -u roomscanner-production-poll` on the controller shows the service, the version and the reason, including the reason that the server gave. To retry a version that failed for an outside reason, delete `/var/lib/roomscanner-production/COMPONENT.failed` on that server. The next attempt follows within ten minutes.

**To stop a server at once**, write the reason to `/var/lib/roomscanner-production/halted` on it. It then refuses every release, also one that is already approved or still uploading. Only a replacement that has already started finishes or rolls back. Delete the file to continue. If the file already exists, add your reason and follow the next paragraph instead.

**To recover a held deployment**, keep automatic release delivery stopped and follow the approved operator recovery procedure:

1. Review the controller hold and the guest's `halted` and deployment records. Establish the expected approved revision and exact digest (the prior digest comes from its verified release record). If the public check failed, the operator must explicitly decide whether to keep the verified candidate or roll back; do not infer that decision from a healthy public endpoint.
2. After the authorized operator fixes a failed guest rollback, clear only the guest's `halted` file as in the existing guest recovery procedure. A controller check while the public hold is present asks each server for `current`, allowing it to reconcile the previously authorized operation; it does not send another release and never clears the controller hold. The guest's recovery command verifies its existing rollback, or leaves the guest held if it cannot recover. If a separately authorized manual recovery is needed, follow the existing manual rollout guide; do not edit the release record.
3. Confirm the actual running approved image/digest and expected revision, readiness and affected dependency routes on the target. Run its reviewed local authenticated smoke and the separate public authenticated journey, and record both passing with the expected healthy revision and rollback disposition. A `current` report alone, an account-free check or a public HTTP 200 is not sufficient. If evidence is missing or either check fails, keep the hold in place.
4. Only the authorized operator, after recording that recovery evidence, may clear `public-smoke.halted`. Do not remove it just to retry delivery. Resume automatic delivery only after the otherwise applicable release and activation conditions are satisfied.
