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

### Refunds that need a person

Commerce looks for an unconfirmed refund every 30 seconds and never sends it twice. After 24 hours it sets `flagged_at` once and logs `Refund needs a manual check` with the action ID. List the open ones:

```sql
select action_id, original_reference, pending_since, flagged_at
from commerce_settlement
where operation = 'REFUND' and status = 'PENDING' and flagged_at is not null;
```

Search the Stripe sandbox for the payment in `original_reference`. If the refund exists, leave the row alone, because the next lookup completes it. If it does not exist, agree the next step with the owner before anyone refunds by hand. Do not edit the row or the booking.

### Booking decline response compatibility

The optional `reason` property is off by default. Keep
`roomscanner.commerce.payment-decline-reason.enabled` off until strict clients
have moved to the compatible decline schema at API Contract `77f6065`. The
existing `code`, customer-safe `message`, and `traceId` are always sent. A
missing reliable category still omits `reason` when enabled; rollback is to
disable the property without discarding any stored categories.
