# ADR-002: Customer Portal service boundaries

- **Status:** Proposed for CP peer review
- **Date:** 2026-11-24
- **Decision record:** [Architecture issue #5](https://github.com/ISYS3462-Group10HN/customer/issues/5)

## Context

The original scaffold separated booking coordination, payment and a partner adapter. The M1 design groups work into five business services. CP uses the same map for the C4 views, data model and proposed M2 bootstrap. [ADR-001](ADR-001-team-monorepo.md) covers repository layout.

## Proposal

| Service | Owns | Proposed M2 directory |
|---|---|---|
| Identity and Profile | Account shards, identifier directory, login, sessions, profile and avatars | `services/identity-service` |
| Discovery | Search orchestration and cache for Provider and PMS results | `services/discovery-service` |
| Commerce | CP orders, payments and Premium entitlement | `services/commerce-service` |
| Regional Engagement | Events, favourites, suggestions and notifications | `services/event-service` |
| Reviews | Eligibility projection, active reviews, archive and on-demand statistics | `services/review-service` |

Place partner and payment adapters in the service that owns the use case. Kafka carries inter-service traffic. Each service owns its durable data and connection configuration. The gateway routes REST using Eureka. Keep deployment consistent with the [C4 views](../design/C4-Views.md).

## Alternatives considered

| Option | Benefit | Cost and decision |
|---|---|---|
| One deployable CP application with internal modules | Fewer deployments; a booking and its payment record could share a local transaction. | Search, checkout and reviews would share a release and failure boundary. It would not demonstrate independently deployable business services for the Ultimo target. Not selected. |
| Separate booking coordinator, payment service and shared partner adapter (original scaffold) | Payment processing or partner integration could be deployed independently. | A checkout would cross another CP service boundary to record its payment state. A shared adapter would also couple unrelated booking, search and event workflows to one release. Not selected for the proposed scope. |
| Five business services, with adapters owned by the calling use case (proposed) | Commerce owns both checkout writes: it first saves the order and payment attempt, then saves verified capture and the booking outbox command together. Discovery can scale search without scaling checkout. | Commerce couples booking and Premium availability. Each service that calls PP must handle its own retries and correlation against the shared contract. Stripe and PP operations are outside both local transactions. |

## How to check the boundary

- **Booking:** Commerce calls Stripe over HTTPS and sends booking requests to PP over Kafka after verified capture. PP owns the inventory decision. If the Stripe response is lost, leave the existing attempt pending and reconcile it with the same gateway idempotency key and payment references; do not create another charge. If the PP outcome is unknown after verified capture, reconcile using the original order ID.
- **Discovery and engagement:** Discovery owns search orchestration, not partner inventory. Regional Engagement owns favourites and notifications; PP supplies recommendations. Neither is an alternate owner of Commerce payment state.
- **Partner readiness:** Use the [CP–PP integration decisions](../design/CP-PP-Integration-Decisions.md) for wire-level responsibilities. [Team 20’s M1 confirmation](https://github.com/ISYS3462-Squad10HN/api-contract/pull/6#issuecomment-7305072262) marks local PP quote request/reply, reconciliation lookup before a booking ID exists, and reconciliation updates as **contract-compatible mocks only** for M1, not live Kafka evidence. The [separate PMS agreement](https://github.com/ISYS3462-Squad10HN/customer/issues/31) does not turn PMS into a CP microservice. The [interactive PMS timeout check](https://github.com/ISYS3462-Squad10HN/customer/issues/53) tracks the time budget separately; this ADR does not set one.

Compare the above with the [design report](../design/Design-Report.md), [C4 views](../design/C4-Views.md) and [CP data ownership](../design/Customer-Data-Model.md). Peer review of this comparison is still required before changing the ADR status.

## Consequences

Commerce persists the order and payment attempt before calling Stripe. After it verifies capture, it records that result and queues the booking command in the same second local transaction. Provider reservations and sandbox charges still need idempotency and reconciliation across systems. A Commerce outage affects both bookings and Premium purchase. Discovery can scale independently and retain a short-lived projection of public search results. Reviews can query only the shards needed for a statistics request.

The five service boundaries also define the proposed bootstrap layout. Partner payloads are defined in the CP–PP and PMS contracts.

## Requirements

BE-U01–U09, INT-U01–U03, DEP-U01–U05 and ARCH-D01/D02/D04–D06.
