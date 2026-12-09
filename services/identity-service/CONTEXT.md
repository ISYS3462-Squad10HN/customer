# identity-service

Account directory, registration, sessions, profile and shard movement.

C4: [Identity and Profile container](../../docs/design/M2-C4-Views.md#backend-container-diagram). External systems: Google Identity, email service.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep the Java packages under io.roomscanner.customer.identity. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8081.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Trace registration and login through the authoritative directory. Prove account uniqueness, refresh rotation and stale route fencing.
