# Automatic production delivery

Publishing a stable release `COMPONENT/vX.Y.Z` deploys it. Every two minutes the production controller compares the highest published version of each service with the version on each server, and deploys the ones that are behind. There is no approval file and no manual step per release. Publishing the release is the approval.

## What happens to a release

1. The [controller](../../scripts/release/production_poll.py) finds the release and its `release.yml` run. The run must have succeeded, and its commit must be on protected `main`.
2. It downloads the image and release record that this run built. It checks GitHub's digest, the image checksum, and the source and commit labels inside the image.
3. It signs a request for one service on one server and sends it over SSH. The controller opens every connection, so no port is forwarded and no public port is added.
4. The [server](../../scripts/deploy/production/apply.py) verifies the signature and the checksum, and loads the image while the old version keeps running.
5. It replaces that one container and waits up to three minutes for the health check. The service is down while it restarts.
6. If the check fails, it starts the previous image again and remembers the failed version. The previous image always stays on the server.

Services deploy one at a time in this order: registry, backend services, gateway, web. Identity and Review run on two servers. The second server is only updated after the first one succeeds.

## Edge cases

| Case | Result |
|---|---|
| Several services release together | Each deploys in order. One failure does not block the others. |
| A release arrives during a deployment | The next check deploys it. |
| Two checks overlap | The second one waits for the next tick. Each server also refuses a second request while one is running. |
| The release build is running or has not started | The controller waits. A failed build is refused until it is re-run or a newer release is published. |
| Draft, pre-release or unknown tag | Ignored. A pre-release that is later marked stable has no build, so it never deploys. Publish a new version instead. |
| The newest release is deleted, or an older one is published | Nothing changes. A server never moves to a lower version. |
| Changed request or image, or a request for another server | Refused before the image is loaded. |
| GitHub is down or limits requests | Nothing changes. The next check tries again. |
| The connection drops or stalls during the upload | Nothing changes. The server gives up after 15 minutes, and a later check tries again. |
| A server stops answering during a deployment | The controller gives up after 30 minutes and goes on with the other services. |
| A restart in the middle of a deployment | The next check keeps the new version if it is healthy, retries if the switch had not happened, and otherwise rolls back. |
| The disk is nearly full | Refused before the image is loaded. |
| The new version is unhealthy | Rolled back. The same version is not tried again, so a broken release cannot restart production every two minutes. Publish a newer release. |
| The service was already down before the release | The release is still deployed, so a fix can go out. It is retried until the service recovers. |
| The rollback is unhealthy too | The service stays down and each check reports the failed version. A newer release of that service can still fix it, and other services still deploy. |
| The rollback cannot start the old container | The server retries it at each check and deploys nothing else until it starts. |

## Not covered

- **Database changes are not rolled back.** A migration must keep working with the previous version. Remove or rename columns in a later release than the one that stops using them.
- **Two servers can differ.** If Identity or Review succeeds on the first server and fails on the second, the first keeps the new version until a newer release is published.
- **Compose files and `.env.vm` are not updated.** A release that needs a new variable, port or mount runs with the old settings. Update them on the server before you publish it.
- **Images expire seven days after the build.** A release that was not deployed by then is refused. Publish a newer one.
- **Health is each service's own readiness check.** It does not prove a customer journey across services.
- **The GitHub attestation is not checked directly.** `release.yml` only succeeds after it attests the published image, and a run that did not succeed is refused. The controller does not verify the attestation itself, because it installs the build's own artifact, whose digest differs from the registry's. Trust comes from GitHub's API over HTTPS: the release workflow, a commit on protected `main` and the artifact digest. Anyone who can publish a release of a commit on `main` can deploy it.

## Installation

Controller, with its own keys. Never reuse a Testing key.

1. Copy `production_poll.py` and `testing_poll.py` from reviewed `main` to `/usr/local/lib/roomscanner-production-cd/`, owned by root.
2. Create the system user `roomscanner-production-poll`, without a login shell, Docker or sudo.
3. In `/etc/roomscanner-production-controller/` (mode 0750, group `roomscanner-production-poll`), put `github-read-token` (a GitHub App token with Contents and Actions read, refreshed by its own timer), `production-signing-key`, and `ssh_config` with its `known_hosts` and transport key. Keep the token and signing key owned by root with mode 0600, because systemd passes them on. The poll user needs to read `ssh_config` and `known_hosts`, and must own the transport key with mode 0600.
4. In `ssh_config`, define `roomscanner-production-backend-a`, `-backend-b`, `-infra` and `-web`. Pin each host key, and set `BatchMode yes`, `IdentitiesOnly yes`, `StrictHostKeyChecking yes`, `ConnectTimeout 10`, `ServerAliveInterval 15` and `ClearAllForwardings yes`.
5. Install both units. Enable the timer only after the checks below pass.

Each server:

1. Install `apply.py` as `/usr/local/sbin/roomscanner-apply-production`, mode 0755, owned by root. Create `/var/lib/roomscanner-production`, mode 0700.
2. Create the user `roomscanner-production-ingest` with the shell `/bin/sh` and no password. A `nologin` shell would also block the forced command. Allow it one command in sudoers: `roomscanner-production-ingest ALL=(root) NOPASSWD: /usr/local/sbin/roomscanner-apply-production ""`.
3. In a root-owned `authorized_keys`, add the controller's transport key with `restrict,command="/usr/bin/sudo -n /usr/local/sbin/roomscanner-apply-production"`.
4. Put the public signing key at `/etc/roomscanner-production/handoff.pub`, and create `/etc/roomscanner-production/target.json`:

   ```json
   {
     "role": "web",
     "machine_id": "contents of /etc/machine-id",
     "records": "/opt/roomscanner/deployed",
     "env_file": "/opt/roomscanner/.env.vm",
     "compose_files": {"web": ["/opt/roomscanner/source/infra/compose.dev.yml", "..."]}
   }
   ```

   List for each service the Compose files that its running container was started with, without the generated image file.
5. Check that `deployed/COMPONENT.json` exists for each service and names the version that is running.

Before enabling the timer, send `current` to each server, deploy one real release, and deploy one deliberately unhealthy build to see it roll back.

## Look into a failure

`journalctl -u roomscanner-production-poll` on the controller shows the service, the version and the reason, including the reason that the server gave. To retry a version that failed for an outside reason, delete `/var/lib/roomscanner-production/COMPONENT.failed` on that server.
