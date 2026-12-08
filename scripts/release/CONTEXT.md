# Service releases

## Inputs

- A published stable GitHub Release tagged COMPONENT/vX.Y.Z (a tag name, not a path) at a commit on main.
- The component’s last successful record on the target and the scanned image in GHCR, when available.
- A provisioned Linux Compose target and a dedicated GitHub Actions runner for trusted release jobs.

## Process

1. Publish the release for the component you want to ship. For instance, `commerce-service/v1.4.0` and `web/v2.1.0` can point to the same commit and ship independently. A Git tag by itself has no release trigger.
2. The [workflow](../../.github/workflows/release.yml) checks main ancestry, reads the selected component’s last successful commit and checks its runtime diff. The first deployment establishes the baseline. An unchanged component skips the build and rollout. Shared changes are checked only against the component named in the tag.
3. If GHCR has the release-verified `git-COMMIT` image for that component, reuse its digest. Otherwise the workflow calls the component CI jobs for that component only, including the 90% coverage gates. It publishes that scanned image to `ghcr.io/OWNER/REPO-COMPONENT`. Release tags are service versions. Deployments reference digests.
4. Roll out the selected image with Compose and probe readiness. The deployment lock and baseline check protect against overlapping releases for the same component. On failure, the rollout tries to restore that component’s previous image. Keep previous digests in the registry so rollback can still pull them.
5. Cross-service E2E and k6 remain separate manual PR checks. Plan the rollout order for coordinated API, event or database schema changes. An image rollback does not reverse persisted migrations.

## Configure the target

Use Docker Engine 28.1 or newer (active daemon API 1.49+) and Compose 2.36 or newer, Bash, jq and flock on a dedicated x86-64 Linux target. Use a restricted self-hosted runner with the `roomscanner-deploy` label and reserve it for trusted release jobs. Install and test Docker access for that runner account. Set repository variable `ROOMSCANNER_DEPLOY_ROOT` to an absolute runner-accessible path on that target. The same single-host target must serve the inventory and rollout jobs. Use the [five-VM bootstrap](../../infra/five-vm-layout.md) for per-VM placement and sequential updates of replicated workloads.

Provision the target from reviewed main using the repository’s `infra/` directory and its data initialization files. Keep `.env.deploy` and `deployed/` outside the runner checkout. Use a different `openssl rand -hex 24` value for each credential key listed in [the local template](../../infra/.env.dev.example). Store that file at the target root with owner-only permissions. The target uses its own persistent volumes and service networks.

Initialize the stateful dependencies once from the target root:

```bash
docker compose --env-file .env.deploy -f infra/compose.dev.yml -f infra/compose.deploy.yml \
  up -d --no-build postgres kafka kafka-init redis-identity redis-discovery redis-commerce redis-event redis-notification redis-review
docker compose --env-file .env.deploy -f infra/compose.dev.yml -f infra/compose.deploy.yml wait kafka-init
```

For an existing PostgreSQL volume, provision the Notification role/database through the reviewed deployment migration before releasing Notification; initialization scripts only run on a fresh volume. Configure HTTPS below before enabling releases. Set `ROOMSCANNER_DEPLOY_ENABLED=true` after the target, runner and TLS files are ready. For a fresh installation, publish registry and gateway releases before the first web release, and provision the data tier before the first business service release. Keep release automation on protected main and restrict who can publish service release tags. Give the repository’s workflow access to its GHCR packages.

### Configure HTTPS ingress

In .env.deploy, set ROOMSCANNER_SERVER_NAME to the portal hostname and ROOMSCANNER_TLS_DIR to an absolute directory containing fullchain.pem and privkey.pem for that hostname. The Compose host must allow the Nginx container to read the certificate files. Set ROOMSCANNER_HTTPS_PORT=443 and ROOMSCANNER_HTTPS_BIND_IP to the intended host listener address when serving the portal on the network. The defaults bind HTTPS to loopback port 3443.

After the first web release, start Nginx from the configured target root. The deployment script uses the same ingress overlay for subsequent component releases.

```bash
docker compose --env-file .env.deploy -f infra/compose.dev.yml -f infra/compose.deploy.yml -f infra/compose.ingress.yml up -d --no-deps nginx
```

Reload Nginx after renewing the certificate. The manual PR suite uses this same template with its own disposable TLS certificate and a PR-only gateway route.

## Outputs

- One GHCR digest per released component-image revision.
- One atomic record per successful component rollout in `deployed/COMPONENT.json`, with its version, commit and digest.

## Check

Publish a Commerce release from a revision that also changed Review. Confirm only Commerce builds or rolls out and only its record advances. Re-run a release with the same baseline and a published image to confirm it reuses the digest. Confirm a failed readiness probe restores the previous healthy component image and preserves its record.
