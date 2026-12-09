# service-registry

Eureka registration and service resolution.

C4: [Service registry container](../../docs/design/M2-C4-Views.md#backend-container-diagram).

## Inputs

- [Infrastructure contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep infrastructure behaviour in this module and domain rules in the owning service.
2. Verify readiness and restrict the process to its intended network boundary.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8761.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Test standalone health and require registry credentials for the Eureka API. Keep registration off the public network.
