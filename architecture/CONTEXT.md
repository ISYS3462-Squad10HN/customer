# Architecture and contracts

One job: trace a change from its C4 element to the folder, contract and data owner that implement it.

## Inputs

- Reference: [M2 C4 views](../docs/design/M2-C4-Views.md), [reviewed M1 views](../docs/design/C4-Views.md), [ADR-002 service boundaries](../docs/decisions/ADR-002-customer-service-boundaries.md) and [reviewed M1 data model](../docs/design/Customer-Data-Model.md). The M2 Notification scaffold does not establish a reviewed Notification data model.
- Reference: [shared API contract repository](https://github.com/ISYS3462-Squad10HN/api-contract). A sibling checkout named api-contract can be used for local drafts. Select the revision before tracing the operation or event. Start with [API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11) and [CP #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98). Verify current owner replies before using the historical M1 examples.
- Working: the implementation issue and the affected OpenAPI operation, AsyncAPI channel, C4 view and model section.

Do NOT load: every C4 view, or the whole contract. Open the one view and operation the issue touches.

## C4 to code

The C4 names are the design's. The folder names are the code's. This table is the only place they are joined; ADR-002 records why the boundaries exist.

| C4 container (level 2) | Folder | Component view (level 3) |
|---|---|---|
| Single-page app | [apps/web](../apps/web/CONTEXT.md) | [Room Discovery](../docs/design/M2-C4-Views.md#frontend-1-room-discovery-business-component), planned at `src/features/discovery`; [headless paged results](../docs/design/M2-C4-Views.md#frontend-2-headless-paged-results), planned at `src/shared/headless/paged-results` |
| Static web server | [infra/docker/web.conf](../infra/docker/web.conf), [web.Dockerfile](../infra/docker/web.Dockerfile) | none |
| API gateway | [infra/api-gateway](../infra/api-gateway/CONTEXT.md) | none |
| Service registry | [infra/service-registry](../infra/service-registry/CONTEXT.md) | none |
| Identity and Profile | [services/identity-service](../services/identity-service/CONTEXT.md) | none |
| Discovery | [services/discovery-service](../services/discovery-service/CONTEXT.md) | none |
| Commerce | [services/commerce-service](../services/commerce-service/CONTEXT.md) | [Commerce](../docs/design/M2-C4-Views.md#backend-1-commerce-service) |
| Notification (M2 scaffold) | [services/notification-service](../services/notification-service/CONTEXT.md) | [Notification boundary](notification-boundary.md) |
| Regional Engagement | [services/event-service](../services/event-service/CONTEXT.md) | [Regional Engagement](../docs/design/M2-C4-Views.md#backend-2-regional-engagement-service) |
| Reviews | [services/review-service](../services/review-service/CONTEXT.md) | none |
| Kafka broker | [infra/data/kafka.sh](../infra/data/kafka.sh), `kafka` in [compose.dev.yml](../infra/compose.dev.yml) | none |
| PostgreSQL, Redis, MinIO stores | [infra/data/postgres.sql](../infra/data/postgres.sql), [compose.dev.yml](../infra/compose.dev.yml) | none |

Deployment: the [five-machine table](../docs/design/M2-C4-Views.md#deployment-ultimo-five-machines) is mapped to the deployment template in [five-vm-layout.md](../infra/five-vm-layout.md) and [compose.vm.yml](../infra/compose.vm.yml). External systems (level 1) are in the [system context](../docs/design/M2-C4-Views.md#system-context-supporting-view) and are reached only through the adapters of the owning service.

## Design status for the bootstrap

The agreed design is in [PR #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42) (`docs/design`). The bootstrap already matches it on one Redis per service with a dedicated session store, the Discovery database, Kafka SCRAM over TLS and the five-machine placement. These design elements arrive with their features, not with the bootstrap:

- Gateway rate limits for signed-in customers and for anonymous requests outside `/auth`: [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19). The `/auth` limit and the revocation check are in the [gateway](../infra/api-gateway/CONTEXT.md).
- Identity's separate route Redis for email-to-shard lookups: [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19).
- MinIO avatar storage: [#21](https://github.com/ISYS3462-Squad10HN/customer/issues/21). Until the team decides, Identity stores the converted pictures [in the account shards](../services/identity-service/README.md#avatar-cp-profile-m01).

## Process

1. Find the C4 element in the table above and open its folder's CONTEXT.
2. Trace actor, browser route, gateway, use case, owner and partner. Capture successful, pending, retry and failure states. Resolve contract changes with the other owner.
3. Link decisions to the code and evidence rather than copying the shared specifications.

## Outputs

Versioned architecture decision or contract change linked to the owning issue.

## Check

Compare the operation, data owner, transition, error and mode across contract, model, diagram and implementation. A C4 element with no row above fails. So does a row whose folder is missing, unless the row marks it as planned.
