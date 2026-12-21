# commerce-service

Orders, memberships, payment attempts, settlement and refund execution.

C4: [Commerce container](../../docs/design/M2-C4-Views.md#backend-container-diagram), opened in the [Commerce component view](../../docs/design/M2-C4-Views.md#backend-1-commerce-service). External system: Stripe. Partner: Provider Portal.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- [Commerce rehearsal and recovery checks](../../verification/commerce-demo.md) for the local fixture and its payment boundaries.
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep the Java packages under io.roomscanner.customer.commerce. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.
4. Redis is a cache only. `ReplyCache` (`adapters/out/ReplyCacheRedisAdapter`) holds correlated Kafka replies for 120 s; Postgres stays authoritative, so treat a Redis miss or failure as a miss, never an error.
5. For PMS requests, commit the inbox receipt, owner change and reply together. The local PP handlers record their receipts separately and handle replay by order, revision and payment action.
6. Readiness includes `db` and `redis`. After changing data wiring, run `verification/commerce-data.ps1` against the demo stack.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8083.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Use an idempotent order and separate payment attempts. Prove PP authorisation, reconciliation, and independent refund and provider reversal outcomes.
