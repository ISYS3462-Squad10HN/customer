# discovery-service

Provider search, room details, scoped result cursors and public result cache.

C4: [Discovery container](../../docs/design/M2-C4-Views.md#backend-container-diagram). Partners: Provider Portal, shared PMS.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

Read [M2 partner discovery](../../docs/design/M2-PMS-Integration.md#discovery-flow) for the market, branch and cursor invariants. `PmsCatalogue` is the partner port. The demo binding exists only on the test classpath.

## Process

1. Keep the Java packages under io.roomscanner.customer.discovery. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8082.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Keep the source squad through details and checkout. Test changed filters, stale pages, PP timeouts and duplicate provider IDs.
