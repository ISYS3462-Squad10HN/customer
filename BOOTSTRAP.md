# Customer Portal monorepo bootstrap

Implementation draft for [issue #32](https://github.com/ISYS3462-Group10HN/customer/issues/32), part of [M2 #13](https://github.com/ISYS3462-Group10HN/customer/issues/13). The service names follow the proposal in [ADR-002 / PR #23](https://github.com/ISYS3462-Group10HN/customer/pull/23). The older placeholder READMEs remain available while that design review is open. Start with [AGENTS.md](AGENTS.md) for task routing.

| Directory | Responsibility | Local port |
|---|---|---:|
| [apps/web](apps/web/CONTEXT.md) | React, TypeScript and Vite customer web app | 5173 in development or 3000 in Compose |
| [services/identity-service](services/identity-service/CONTEXT.md) | Accounts, profiles and sessions | 8081 |
| [services/discovery-service](services/discovery-service/CONTEXT.md) | Provider search and room details | 8082 |
| [services/commerce-service](services/commerce-service/CONTEXT.md) | Orders, Premium, payment and settlement | 8083 |
| [services/event-service](services/event-service/CONTEXT.md) | Events, favourites, notifications and SSE | 8084 |
| [services/review-service](services/review-service/CONTEXT.md) | Reviews, eligibility and rating statistics | 8085 |
| [infra/api-gateway](infra/api-gateway/CONTEXT.md) | Browser ingress | 8080 |
| [infra/discovery-server](infra/discovery-server/CONTEXT.md) | Eureka registry | 8761 |

The modules expose readiness and can run independently. Implement business endpoints, persistence, and Kafka bindings in their owning feature issues using the [architecture and contract references](architecture/CONTEXT.md). The gateway has no domain routes at scaffold stage.

## Build and check

Use JDK 21, Maven 3.9+, Node 24 and npm.

```sh
mvn --batch-mode --no-transfer-progress verify
npm --prefix apps/web ci
npm --prefix apps/web run lint
npm --prefix apps/web test
npm --prefix apps/web run build
```

Run one service by module name with Maven. For example, `mvn -pl services/identity-service spring-boot:run`. Readiness is at `/actuator/health/readiness`. Start the frontend with `npm --prefix apps/web run dev`.

For the local stack, build the JARs and web bundle as above, copy [the local environment template](infra/.env.dev.example) to `infra/.env.dev` and set an alphanumeric registry password. Then run:

```sh
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml up --build
```

Compose publishes frontend, gateway and registry to loopback. Read the [five-VM layout](infra/five-vm-layout.md) for the later deployment boundaries.

## Continuous integration

[GitHub CI](.github/workflows/ci.yml) plans jobs from the Git diff and always runs **CI required**. A scoped change runs the owning component's tests and builds its image. Shared build inputs and cross-service boundaries can select wider verification. See the [routing rules and checks](scripts/ci/CONTEXT.md).

The frontend owns its Vite build and Docker image. Each Java unit owns its source, tests, executable JAR, dependency SBOM and Docker image. Image artifacts are named by unit and carry the Git revision used in CI. Cross-service smoke reuses selected images and builds any missing units only for that runner, without executing their unit tests. A later release can consume one selected image without rebuilding or restarting its neighbours.
