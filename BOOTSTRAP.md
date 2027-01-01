# Customer Portal monorepo bootstrap

Bootstrap for [issue #32](https://github.com/ISYS3462-Squad10HN/customer/issues/32), part of [M2 #13](https://github.com/ISYS3462-Squad10HN/customer/issues/13). See the [M2 C4 views](docs/design/M2-C4-Views.md) for the current scaffold, the [reviewed M1 diagrams](docs/design/C4-Views.md) for the submitted design, and [ADR-002](docs/decisions/ADR-002-customer-service-boundaries.md) for the original boundaries. Start with [AGENTS.md](AGENTS.md) for task routing. The project agent skills and their first use are in [.claude/SKILLS.md](.claude/SKILLS.md).

| Directory | Responsibility | Local port |
|---|---|---:|
| [apps/web](apps/web/CONTEXT.md) | React, TypeScript and Vite customer web app | 5173 in development or 3000 in Compose |
| [services/identity-service](services/identity-service/CONTEXT.md) | Accounts, profiles and sessions | 8081 |
| [services/discovery-service](services/discovery-service/CONTEXT.md) | Provider search and room details | 8082 |
| [services/commerce-service](services/commerce-service/CONTEXT.md) | Orders, Premium, payment and settlement | 8083 |
| [services/event-service](services/event-service/CONTEXT.md) | Events, favourites and suggestion eligibility | 8084 |
| [services/notification-service](services/notification-service/CONTEXT.md) | In-app inbox, SSE and channel delivery scaffold | 8086 |
| [services/review-service](services/review-service/CONTEXT.md) | Reviews, eligibility and rating statistics | 8085 |
| [infra/api-gateway](infra/api-gateway/CONTEXT.md) | Browser ingress | 8080 |
| [infra/service-registry](infra/service-registry/CONTEXT.md) | Eureka registry | 8761 |

The modules expose readiness and can run independently. Implement business endpoints, persistence, and Kafka bindings in their owning feature issues using the [architecture and contract references](architecture/CONTEXT.md). The gateway has no domain routes at scaffold stage. The [M2 Notification Service](architecture/notification-boundary.md) extends the M1 baseline without enabling email delivery or live Inbox/SSE service access. Protected gateway route definitions are not proof of a deployed or authenticated service.

## Build and check

Use JDK 25 (LTS), Maven 3.9+, Node 26 LTS (see `apps/web/.node-version`) and npm. Keep the local Docker builder on the same patch when updating the pin. Confirm that `mvn -v` reports Java 25 before building.

```sh
mvn --batch-mode --no-transfer-progress verify
npm --prefix apps/web ci
npm --prefix apps/web run lint
npm --prefix apps/web run coverage
npm --prefix apps/web run build
```

## Required formatting on code pull requests

The existing **CI required** check includes Spotless for selected Java modules and Prettier for selected web changes. The checks use the fixed formatter versions in the Maven profile and npm lockfile. They do not rewrite files, run as part of installation, or add a separate branch-protection requirement.

```text
mvn -Pengineering-format spotless:check
npm --prefix apps/web run format:check
```

To fix formatting, run `mvn -Pengineering-format spotless:apply` or `npm --prefix apps/web run format` after the locked frontend install. Review the diff before committing. Prettier checks the web source and Vite config covered by the existing script. Documentation-only PRs do not run the code formatters.

On an existing Windows checkout, if `git ls-files --eol -- '*.css'` shows `w/crlf` after pulling the CSS attributes change, use a fresh clone or re-checkout only the named, unmodified CSS files after checking for staged and unstaged changes. Verify `w/lf` rather than resetting the whole repo.

## Run the portal on one device

Use Docker Engine 28.1 or newer (the active daemon must support API 1.49+) and Docker Compose 2.36 or newer. The stack uses `interface_name` to keep network interface names stable. Check the active daemon with `docker version --format '{{.Server.Version}} {{.Server.APIVersion}}'` and the plugin with `docker compose version --short`. The local Dockerfiles build all Java and web images from source. Copy the local environment template and start the stack from the repository root.

```powershell
Copy-Item infra/.env.dev.example infra/.env.dev
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml up --build
```

Open http://localhost:3000 for the web app. The gateway is at port 8080 and the authenticated Eureka registry is at port 8761. The data services stay on the Compose network.

For local development, use the watch overlay. It syncs frontend source into Vite and rebuilds an affected Java service when its source changes. The Vite API proxy points to the gateway inside Compose.

```powershell
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml -f infra/compose.watch.yml up --watch
```

On Windows Git Bash, run `MSYS_NO_PATHCONV=1 bash infra/data/verify.sh` from the repository root after the stack is running and the verifier environment is set. This prevents Git Bash from rewriting the container path `/bootstrap/verify-kafka.sh` for that command only.

To stop either stack, run Compose down with the same compose and environment files. Named database, broker and Redis volumes persist across restarts. PostgreSQL initializes the six roles and databases when its data volume is first created. If you change a PostgreSQL role password later, update it in the existing database as well. Existing volumes created before the Notification module need its database and role provisioned explicitly, or use a fresh disposable stack. Never delete a shared database volume to initialise the new role.

For direct component work, run the frontend with npm --prefix apps/web run dev or verify a Java module with mvn -pl services/identity-service -am verify. Run the [local stress test](performance/CONTEXT.md) from a second shell while the stack is up. See the [infrastructure map](infra/CONTEXT.md) for service credentials and data ownership.

## Continuous integration

[GitHub CI](.github/workflows/ci.yml) plans jobs from the Git diff and always runs **CI required**. A scoped change runs the owning component's tests and builds its image. Shared inputs can select multiple components. See the [CI context](scripts/ci/CONTEXT.md) for routing, manual E2E, stress tests and the release policy.

For bootstrap PR #33 only, the read-only hosted [fresh-clone smoke](.github/workflows/bootstrap-smoke.yml) builds the submitted head with the documented Docker Compose entry point and checks web, gateway, Eureka, data boundaries and Redis memory pressure. This is not deployed acceptance or a substitute for peer approval. The manual PR validation workflow is available on `main` for changes that need cross-service evidence; it is not an automatic required check.

The frontend owns its Vite build and Docker image. Each Java unit owns its source, tests, executable JAR, dependency SBOM and Docker image. Image artifacts are named by unit and carry the Git revision used in CI. CI requires 90% overall line coverage per verified module and 90% on changed executable lines. It scans the selected images and verifies their checksums. The manual PR validation reuses those images and builds any missing units only for its temporary stack. It checks the shared HTTPS ingress, web proxy, gateway-to-Commerce route, Eureka and data boundaries. The optional stress suite runs k6 against the same stack. See the [PR and branch protection procedure](scripts/ci/CONTEXT.md#pull-requests-and-releases) and the [service release setup](scripts/release/CONTEXT.md).
