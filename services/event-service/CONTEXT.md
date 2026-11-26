# event-service

Regional events, favourites, suggestion timing, inbox and SSE.

C4: [Regional Engagement container](../../docs/design/C4-Views.md#backend-container-diagram), opened in the [Regional Engagement component view](../../docs/design/C4-Views.md#backend-2-regional-engagement-service). External system: email service. Partner: Provider Portal.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep the Java packages under io.roomscanner.customer.event. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8084.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Verify current favourite and schedule revisions and Premium expiry before delivery. Replay the inbox only for the current recipient.
