# Customer Portal monorepo bootstrap

Implementation draft for [issue #32](https://github.com/ISYS3462-Group10HN/customer/issues/32), part of [M2 #13](https://github.com/ISYS3462-Group10HN/customer/issues/13). The service names follow the proposal in [ADR-002 / PR #23](https://github.com/ISYS3462-Group10HN/customer/pull/23). The older placeholder READMEs remain available while that design review is open. Start with [AGENTS.md](AGENTS.md) for task routing.

## Project-scoped agent skills

Every teammate gets three agent skills in Claude Code for this repository:

- **icm-architect** — Design processes and initiatives into ICM workspaces
- **ponytail** — Lazy senior dev philosophy: write minimal, correct code without over-engineering
- **taste-skill** (`design-taste-frontend`) — Visual design direction and critique

`icm-architect` is committed in `.claude/skills`. Claude Code offers to install the ponytail and taste-skill plugins when you trust the folder. See [.claude/SKILLS.md](.claude/SKILLS.md) for first use.

---

| Directory | Responsibility | Local port |
|---|---|---:|
| [apps/web](apps/web/CONTEXT.md) | React, TypeScript and Vite customer web app | 5173 in development or 3000 in Compose |
| [services/identity-service](services/identity-service/CONTEXT.md) | Accounts, profiles and sessions | 8081 |
| [services/discovery-service](services/discovery-service/CONTEXT.md) | Provider search and room details | 8082 |
| [services/commerce-service](services/commerce-service/CONTEXT.md) | Orders, Premium, payment and settlement | 8083 |
| [services/event-service](services/event-service/CONTEXT.md) | Events, favourites, notifications and SSE | 8084 |
| [services/review-service](services/review-service/CONTEXT.md) | Reviews, eligibility and rating statistics | 8085 |
| [infra/api-gateway](infra/api-gateway/CONTEXT.md) | Browser ingress | 8080 |
| [infra/service-registry](infra/service-registry/CONTEXT.md) | Eureka registry | 8761 |

The modules expose readiness and can run independently. Implement business endpoints, persistence, and Kafka bindings in their owning feature issues using the [architecture and contract references](architecture/CONTEXT.md). The gateway has no domain routes at scaffold stage.

## Build and check

Use JDK 21, Maven 3.9+, Node 24 and npm.

```sh
mvn --batch-mode --no-transfer-progress verify
npm --prefix apps/web ci
npm --prefix apps/web run lint
npm --prefix apps/web run coverage
npm --prefix apps/web run build
```

## Run the portal on one device

Use Docker with Compose 2.36 or newer. The local Dockerfiles build all Java and web images from source. Copy the local environment template and start the stack from the repository root.

```powershell
Copy-Item infra/.env.dev.example infra/.env.dev
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml up --build
```

Open http://localhost:3000 for the web app. The gateway is at port 8080 and the authenticated Eureka registry is at port 8761. The data services stay on the Compose network.

For local development, use the watch overlay. It syncs frontend source into Vite and rebuilds an affected Java service when its source changes. The Vite API proxy points to the gateway inside Compose.

```powershell
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml -f infra/compose.watch.yml up --watch
```

To stop either stack, run Compose down with the same compose and environment files. Named database, broker and Redis volumes persist across restarts. PostgreSQL initializes the five roles and databases when its data volume is first created. If you change a PostgreSQL role password later, update it in the existing database as well.

For direct component work, run the frontend with npm --prefix apps/web run dev or verify a Java module with mvn -pl services/identity-service -am verify. Run the [local stress test](performance/CONTEXT.md) from a second shell while the stack is up. See the [infrastructure map](infra/CONTEXT.md) for service credentials and data ownership.

## Continuous integration

[GitHub CI](.github/workflows/ci.yml) plans jobs from the Git diff and always runs **CI required**. A scoped change runs the owning component's tests and builds its image. Shared inputs can select multiple components. See the [CI context](scripts/ci/CONTEXT.md) for routing, manual E2E, stress tests and the release policy.

The frontend owns its Vite build and Docker image. Each Java unit owns its source, tests, executable JAR, dependency SBOM and Docker image. Image artifacts are named by unit and carry the Git revision used in CI. CI requires 90% overall line coverage per verified module and 90% on changed executable lines. It scans the selected images and verifies their checksums. The manual PR validation reuses those images and builds any missing units only for its temporary stack. It checks the shared HTTPS ingress, web proxy, gateway-to-Commerce route, Eureka and data boundaries. The optional stress suite runs k6 against the same stack. See the [PR and branch protection procedure](scripts/ci/CONTEXT.md#pull-requests-and-releases) and the [service release setup](scripts/release/CONTEXT.md).
