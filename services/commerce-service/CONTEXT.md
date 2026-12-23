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

### Booking decline response compatibility

The optional `reason` property is off by default. Keep
`roomscanner.commerce.payment-decline-reason.enabled` off until strict clients
have moved to the compatible decline schema at API Contract `77f6065`. The
existing `code`, customer-safe `message`, and `traceId` are always sent. A
missing reliable category still omits `reason` when enabled; rollback is to
disable the property without discarding any stored categories.

### Refunds that need a person

Commerce looks for an unconfirmed refund every 30 seconds and never sends it twice. After 24 hours it sets `flagged_at` once and logs `Refund needs a manual check` with the action ID. Trust this query over the log:

```sql
select s.action_id, s.original_reference, p.processor_account, s.pending_since, s.flagged_at
from commerce_settlement s join commerce_payment p on p.id = s.payment_id
where s.operation = 'REFUND' and s.status = 'PENDING' and s.flagged_at is not null;
```

1. Open the Stripe account in `processor_account`. Commerce checks only the account it runs with, so a refund from another account never completes by itself.
2. Find the payment in `original_reference` and look at its refunds.
3. If exactly one refund has `actionId` metadata equal to `action_id`, wait. Commerce completes the row once Stripe finishes that refund.
4. If two refunds have that `actionId`, or one has a different amount, stop and ask the owner. Commerce cannot complete the row.
5. If a refund exists without `actionId`, do not refund again. Agree with the owner to add `actionId` to that refund.
6. If there is no refund at all, agree the next step with the owner. Refund only through the Stripe API, for the full amount, against the same payment and with `actionId` set to `action_id`, so that Commerce can find it.

Never refund outside Stripe while the row is pending, because the customer could be paid twice. Do not edit the row or the booking.
