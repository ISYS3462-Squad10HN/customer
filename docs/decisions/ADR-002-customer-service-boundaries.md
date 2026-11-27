# ADR-002: Customer Portal service boundaries

- **Status:** Proposed for CP peer review
- **Date:** 2026-11-24
- **Decision record:** [Architecture issue #5](https://github.com/ISYS3462-Group10HN/customer/issues/5)

## Context

The original scaffold separated booking coordination, payment and a partner adapter. The M1 design groups work into five business services. CP uses the same map for the C4 views, data model and proposed M2 bootstrap. [ADR-001](ADR-001-team-monorepo.md) covers repository layout.

## Alternatives considered

- **Single modular application.** A shared deployment and transaction boundary would simplify operations. It would also make login, search and ratings share a release and scaling unit, and would not satisfy the Ultimo independent deployment requirement.
- **Separate booking and payment services.** Each could release independently, but checkout would need coordination across two services before talking to Provider Portal. Keeping both in Commerce allows one local commit for the order, payment attempt and outbox. A Commerce outage still affects both checkout and Premium purchases.
- **Five business services.** The proposal meets the deployment requirement and lets search and checkout evolve independently, at the cost of more deployments and versioned contracts. Provider-side booking remains outside the local transaction and still needs idempotency and reconciliation.

See the [design report](../design/Design-Report.md) and [M1 design review](https://github.com/ISYS3462-Group10HN/customer/pull/42). Formal ADR acceptance remains a peer decision tracked in issue #5.

## Proposal

| Service | Owns | Proposed M2 directory |
|---|---|---|
| Identity and Profile | Account shards, identifier directory, login, sessions, profile and avatars | `services/identity-service` |
| Discovery | Search orchestration and cache for Provider and PMS results | `services/discovery-service` |
| Commerce | CP orders, payments and Premium entitlement | `services/commerce-service` |
| Regional Engagement | Events, favourites, suggestions and notifications | `services/event-service` |
| Reviews | Eligibility projection, active reviews, archive and on-demand statistics | `services/review-service` |

Place partner and payment adapters in the service that owns the use case. Kafka carries inter-service traffic. Each service owns its durable data and connection configuration. The gateway routes REST using Eureka. Keep deployment consistent with the [C4 views](../design/C4-Views.md).

## Consequences

Commerce can persist an order, payment attempt and outbox record in one local transaction. Provider reservations and sandbox charges still need idempotency and reconciliation across systems. A Commerce outage affects both bookings and Premium purchase. Discovery can scale independently and retain a short-lived projection of public search results. Reviews can query only the shards needed for a statistics request.

The five service boundaries also define the proposed bootstrap layout. Partner payloads are defined in the CP–PP and PMS contracts.

## Requirements

BE-U01–U09, INT-U01–U03, DEP-U01–U05 and ARCH-D01/D02/D04–D06.
