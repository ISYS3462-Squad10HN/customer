# Automatic production delivery

Publishing a stable release `COMPONENT/vX.Y.Z` deploys it. Every two minutes the production controller compares the highest published version of each service with the version on each server, and deploys the ones that are behind. There is no approval file and no manual step per release. Publishing the release is the approval.

## What happens to a release

1. `release.yml` builds the image, publishes it and attests it. [`production-candidate.yml`](../../.github/workflows/production-candidate.yml) then verifies that attestation and uploads the exact registry image, its manifest and the attestation as an artifact.
2. The [controller](../../scripts/release/production_poll.py) finds that artifact. It must come from a successful run of the candidate workflow on `main`. The release commit must be on protected `main` and include the commit that is deployed now.
3. The controller signs a request for one service on one server and sends it over SSH. The controller opens every connection, so no port is forwarded and no public port is added.
4. The [server](../../scripts/deploy/production/apply.py) trusts none of that. Before it changes anything, it checks:
   - the signature, and that the request is for this server and a newer version;
   - the settings in `.env.vm`, with the same check as `deploy.sh`;
   - the running build: attested, running from its recorded digest, healthy, and connected to the other services;
   - GitHub's attestation of the new digest, offline, with `verify-image.sh` and the trust root on the server;
   - the hash of every image part against the attested manifest;
   - that the services it depends on accept connections.
5. It checks the running build again, then replaces that one container by exact digest. The service is down while it restarts.
6. The new version must be healthy, registered with the other services (the web app must reach the gateway) and running from the attested digest. If not, the server starts the previous digest again, checks it the same way and remembers the failed version.
7. If that rollback cannot be verified, the server stops. The controller then deploys nothing to any server until a person clears it.

Services deploy one at a time in this order: registry, backend services, gateway, web. Identity and Review run on two servers. The second server is only updated after the first one succeeds.

## Edge cases

| Case | Result |
|---|---|
| Several services release together | Each deploys in order. A refused release does not block the others. After any failure the controller asks every server for its state, and continues only if none is stopped or silent. |
| A server refuses a release | The other services continue. Every check reports the refusal, and the release is tried again after ten minutes, because each attempt downloads the image. |
| A release arrives during a deployment | The next check deploys it. |
| Two checks overlap | The second one waits for the next tick. Each server also refuses a second request while one is running. |
| The release build or its verification is running, or has not started | The controller waits. A failed build is refused until it is re-run or a newer release is published. |
| Draft, pre-release or unknown tag | Ignored. A pre-release that is later marked stable has no build, so it never deploys. Publish a new version instead. |
| The newest release is deleted, or an older one is published | Nothing changes. A server never moves to a lower version. |
| Changed request, image, manifest or attestation, or a request for another server | Refused before the image is loaded. |
| The release commit does not include the deployed commit | Refused. Publish a release from a later commit on `main`. |
| GitHub is down or limits requests | Nothing changes. The next check tries again. |
| The connection drops or stalls during the upload | Nothing changes. The server gives up after 15 minutes, and a later check tries again. |
| A server cannot be reached | Nothing deploys to any server, because it might be stopped after a failed rollback. |
| A server stops answering during a deployment | The controller gives up after 45 minutes. The next check asks every server for its state first. |
| A restart in the middle of a deployment | The next check keeps the new version if it is healthy, retries if the switch had not happened, and otherwise rolls back. |
| A restart in the middle of a rollback | The server stops, as after a failed rollback, because nobody knows whether the rollback worked. |
| The disk is nearly full | Refused before the image is loaded. |
| The new version is unhealthy | Rolled back. The same version is not tried again, so a broken release cannot restart production every two minutes. Publish a newer release. |
| The service is already unhealthy, or is not running its recorded build | Refused, because there would be no verified build to roll back to. Recover it by hand first. |
| A service that it depends on is down | Refused. The next check tries again. |
| The rollback is unhealthy, cannot start, or cannot be verified | The server stops and nothing deploys anywhere until a person clears it. A restart does not clear it. |

## Not covered

- **Database changes are not rolled back.** A migration must keep working with the previous version. Remove or rename columns in a later release than the one that stops using them.
- **Two servers can differ.** If Identity or Review succeeds on the first server and fails on the second, the first keeps the new version until a newer release is published.
- **Compose files and `.env.vm` are not updated.** A release that needs a new variable, port or mount runs with the old settings. Update them on the server before you publish it.
- **Images expire 14 days after they were verified.** `production-candidate.yml` runs on a schedule and uploads a new copy, so an older release waits for its next run.
- **The checks do not prove a customer journey.** They cover readiness, registration and the running digest. Dependencies are only checked for an open connection, not a login.
- **Coordinated releases are not recognised.** If two services must change together, make each version work with the other's previous version.
- **Nobody is notified.** Failures and stops are only in the controller's journal, and the service unit shows as failed.
- **The stop only binds automatic deployments.** `deploy.sh` still works by hand, so that a person can repair a server. The two cannot replace the same service at the same time, because they share its lock.
- **The controller holds both the GitHub token and the keys to the servers.** Someone who controls it can choose when to deploy, but each server still refuses an image that `release.yml` did not attest for that tag and commit. The server cannot check that the commit is on `main` or includes the deployed one. Only the controller does that.
- **Anyone who can publish a release of a commit on `main` can deploy it.**

## Installation

Controller, with its own keys. Never reuse a Testing key.

1. Copy `production_poll.py` and `testing_poll.py` from reviewed `main` to `/usr/local/lib/roomscanner-production-cd/`, owned by root.
2. Create the system user `roomscanner-production-poll`, without a login shell, Docker or sudo.
3. In `/etc/roomscanner-production-controller/` (mode 0750, group `roomscanner-production-poll`), put `github-read-token` (a GitHub App token with Contents and Actions read, refreshed by its own timer), `production-signing-key`, and `ssh_config` with its `known_hosts` and transport key. Keep the token and signing key owned by root with mode 0600, because systemd passes them on. The poll user needs to read `ssh_config` and `known_hosts`, and must own the transport key with mode 0600.
4. In `ssh_config`, define `roomscanner-production-backend-a`, `-backend-b`, `-infra` and `-web`. Pin each host key, and set `BatchMode yes`, `IdentitiesOnly yes`, `StrictHostKeyChecking yes`, `ConnectTimeout 10`, `ServerAliveInterval 15` and `ClearAllForwardings yes`.
5. Install both units. Leave the timer disabled until [a rollback is verified](#before-the-timer-is-enabled).

Each server:

1. Install `apply.py` as `/usr/local/sbin/roomscanner-apply-production`, mode 0755, owned by root. Create `/var/lib/roomscanner-production`, mode 0700.
2. Put a checkout of reviewed `main` in a root-owned folder. The server uses its `scripts/release/verify-image.sh` and `scripts/release/deploy.sh`.
3. Check that `production-trust/roots.jsonl` and `production-evidence/` exist in the deployment root, as described in [the release guide](../../scripts/release/CONTEXT.md). They, `.env.vm` and `vm-role` must be owned by root, because the scripts only accept files owned by the user who runs them. Run `deploy.sh` as root on this server too. Docker must use the containerd image store, on the same disk as `/var/lib`, because the free space check looks there.
4. Create the user `roomscanner-production-ingest` with the shell `/bin/sh` and no password. A `nologin` shell would also block the forced command. Allow it one command in sudoers: `roomscanner-production-ingest ALL=(root) NOPASSWD: /usr/local/sbin/roomscanner-apply-production ""`.
5. In a root-owned `authorized_keys`, add the controller's transport key with `restrict,command="/usr/bin/sudo -n /usr/local/sbin/roomscanner-apply-production"`.
6. Put the public signing key at `/etc/roomscanner-production/handoff.pub`, and create `/etc/roomscanner-production/target.json`:

   ```json
   {
     "role": "web",
     "machine_id": "contents of /etc/machine-id",
     "root": "/opt/roomscanner",
     "source": "/opt/roomscanner-production-source",
     "registry": "http://REGISTRY_ADDRESS:8761",
     "dependencies": {"web": ["GATEWAY_ADDRESS:8080"]},
     "compose_files": {"web": ["/opt/roomscanner/source/infra/compose.dev.yml", "..."]}
   }
   ```

   `dependencies` lists, for each service, the addresses that must accept a connection before it is replaced. `compose_files` lists the Compose files that its running container was started with, without the generated image file.
7. Check that `deployed/COMPONENT.json` exists for each service. For a service without one, write the version, commit, image and digest that run now. The first deployment verifies this record against GitHub's attestation and the running container, so a wrong record is refused.

## Before the timer is enabled

The timer does not start until `/etc/roomscanner-production-controller/rollback-verified` exists. Create it only after a real rollback worked:

1. Send `current` to each server.
2. Choose a service that runs on one server and has a release waiting. On the controller, write `ONLY=--only=COMPONENT` to `/etc/roomscanner-production-controller/rehearsal`, so that no other service deploys.
3. On that server, create `/var/lib/roomscanner-production/rehearse-rollback`.
4. Start `roomscanner-production-poll.service` once. The new version starts and passes its checks. The server then treats it as failed, restores the previous digest and verifies it. The file on the server is used once.
5. Confirm that the previous version is running and that `current` reports the new one as failed.
6. Delete `/var/lib/roomscanner-production/COMPONENT.failed` on the server, and `COMPONENT.refused` in `/var/lib/roomscanner-production-poll` on the controller. Start the service again and confirm that the release stays.
7. Delete the `rehearsal` file. Create `rollback-verified` with the date and the release in it, then enable the timer. The other waiting releases deploy at the first check.

## Look into a failure

`journalctl -u roomscanner-production-poll` on the controller shows the service, the version and the reason, including the reason that the server gave. To retry a version that failed for an outside reason, delete `/var/lib/roomscanner-production/COMPONENT.failed` on that server. The next attempt follows within ten minutes.

**To clear a stop** after a failed rollback, read `/var/lib/roomscanner-production/halted` on that server and repair the cause. Then delete only that file. The next check starts the previous version again and verifies it. If that fails, the server stops again. If you deployed another build with `deploy.sh` meanwhile, the next check keeps it.
