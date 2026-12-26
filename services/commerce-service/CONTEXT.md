# commerce-service

Orders, memberships, payment attempts, settlement and refund execution.

C4: [Commerce container](../../docs/design/M2-C4-Views.md#backend-container-diagram), opened in the [Commerce component view](../../docs/design/M2-C4-Views.md#backend-1-commerce-service). External system: Stripe. Partner: Provider Portal.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- [Commerce rehearsal and recovery checks](../../verification/commerce-demo.md) for the local fixture and its payment boundaries.
- [Provider Portal exchanges over Kafka](../../verification/commerce-provider-kafka.md) for quotes, bookings, cancellations and settlements. Off by default.
- [PMS exchanges over Kafka](../../verification/commerce-pms-kafka.md) for stays in another squad's room. Off by default.
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep the Java packages under io.roomscanner.customer.commerce. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.
4. Redis is a cache only. `ReplyCache` (`adapters/out/ReplyCacheRedisAdapter`) holds correlated Kafka replies for 120 s; Postgres stays authoritative, so treat a Redis miss or failure as a miss, never an error.
5. For PMS requests, commit the inbox receipt, owner change and reply together. The local PP handlers record their receipts separately and handle replay by order, revision and payment action.
6. `commerce.provider.kafka.enabled` picks one owner for prices and decisions: the Provider Portal's topics (`adapters/out/kafka`) or the local simulation, never both. Send PP the quote's `order_id`, not the booking ID, and keep PP's own IDs as text.
7. `commerce.pms.kafka.enabled` does the same for partner stays: `PartnerBookings` and `PartnerOutcomes` with the PMS topics, or the simulated `PartnerCheckout`. The exchange runs in the `commerce` profile. Its `/demo/partner` address exists only in `commerce-demo`, because the browser contract has none yet. The owner collects the payment, so these orders never enter the capture or settlement queues.
8. Readiness includes `db` and `redis`. After changing data wiring, run `verification/commerce-data.ps1` against the demo stack.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8083.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Use an idempotent order and separate payment attempts. Prove PP authorisation, reconciliation, and independent refund and provider reversal outcomes.

### Profiles

Commerce is off by default. `commerce` serves payments, Premium, order reads and signed Stripe webhooks. It needs `STRIPE_SECRET_KEY` with a test-mode key, `COMMERCE_WEBHOOK_SECRET` and `GATEWAY_COMMERCE_SECRET`, and refuses to start without them. It also asks Stripe for the account at startup, so it cannot start while Stripe is unreachable. Set `STRIPE_PUBLISHABLE_KEY` too, or the card form cannot load. In this profile, a disabled Provider Kafka link returns 503 from `POST /booking-quotes` and never substitutes a fixture. An enabled link selects the real Provider exchange and fails closed until the consumer is ready. Premium still charges a Stripe test card. Bookings accept only a card form token here. The local relay does not run in this mode, so membership events stay in the outbox.

`commerce-demo` turns on `commerce` and adds the fixtures: the payment ledger, the simulated owner and partner, the local relay and the `/demo/` helpers. Never use it in a release. In this profile the Provider Kafka link defaults off, selecting the simulated owner; enabling the link selects the real quotation and booking exchange, with no fixture owner fallback, and requires the drain procedure in the Provider guide. The database binds durably to its first runtime mode and processor account; an unmarked database with any Commerce records, a mismatched marker, incompatible processor provenance or demo records in Commerce-only mode refuses startup. Do not relabel or truncate the marker to migrate. This includes an existing Testing/demo database: the first upgrade of any nonempty unmarked database is intentionally blocked, even when a payment has the expected account, because that does not prove how quotes, entitlements and owner data were created. Before applying this release to such a store, keep the existing runtime and recovery handlers online, then provision a clean isolated database or arrange an independently reviewed migration with all original evidence preserved. Do not just restart the old database on this revision. Mark a class `commerce-demo` only when it answers for a system we do not own.

### Stop new payments without disabling recovery

Keep the same Commerce profile, physical database, Stripe account, webhook secret, gateway and outbox configuration. Set `commerce.checkout.enabled=false` (environment equivalent `COMMERCE_CHECKOUT_ENABLED=false`) on every instance and gracefully replace them. New quote, checkout and first card capture claims are refused; an opened partner payment page still opens; idempotent booking/Premium replies and previously started card attempts remain readable and reconcilable. Do not disable or remove the Commerce profile, change the database/processor, or revert to a fixture runtime while any payment or obligation remains. A claimed capture can continue while the instance shuts down; leave signed callback ingress, payment status/verification, scheduled reconciliation/settlement and entitlement expiry/outbox processing running. Check unresolved started payments (including Premium awaiting a signed capture event), booking dispatch, refunds/settlement and pending outbox; do not infer settlement from a timeout or empty queue alone. Keep the original handler for retries even after apparently settling, and preserve stored entitlement and event history. Re-enable admission only after checking the same account, database and outstanding work; no deletion, reset, conversion or duplicate capture is part of rollback.

See the [database identity cutover and rollback runbook](../../verification/commerce-database-cutover.md) before applying this revision to an existing store. The isolated rehearsal is not a live acceptance or deployment approval.

### Booking decline response compatibility

The optional `reason` property is off by default. Keep
`roomscanner.commerce.payment-decline-reason.enabled` off until strict clients
have moved to the compatible decline schema at API Contract `77f6065`. The
existing `code`, customer-safe `message`, and `traceId` are always sent. A
missing reliable category still omits `reason` when enabled; rollback is to
disable the property without discarding any stored categories.
