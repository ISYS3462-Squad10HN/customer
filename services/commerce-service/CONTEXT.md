# commerce-service

Orders, memberships, payment attempts, settlement and refund execution.

C4: [Commerce container](../../docs/design/M2-C4-Views.md#backend-container-diagram), opened in the [Commerce component view](../../docs/design/M2-C4-Views.md#backend-1-commerce-service). External system: Stripe. Partner: Provider Portal.

## Normal Premium sandbox checkout

The optional `COMMERCE_PREMIUM_CHECKOUT_ORIGIN` is the reviewed, canonical HTTPS portal origin without a path. It is blank by default. The regular checkout returns an absolute URL on this origin; it never derives an origin from the browser request, and the separate local demo retains its relative fixture link. The sandbox card configuration advertises this nonsecret origin only when card input is available in the normal profile. New normal Premium checkout requires both this origin and sandbox card input before creating an unpaid order. With an origin still configured, a known idempotent checkout reply remains available when card input is off; existing payment verification and signed callbacks remain available independently. Keep the configured origin while an attempt may need recovery. Use distinct approved environment settings, leave it blank until review, and do not use real-payment keys or enable demo simulation in normal deployment.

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

`commerce.review-evidence.enabled=true` sends each booking's newest hotel state to Reviews. The message and its rules are in the [booking topic](../review-service/FOUNDATION.md#booking-topic).

`commerce.entitlements.enabled=true` answers the Event Service's Premium questions over Kafka. Topics, messages and the order for turning it on are in [Premium from Commerce](../event-service/CONTEXT.md#premium-from-commerce-90-105).

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Use an idempotent order and separate payment attempts. Prove PP authorisation, reconciliation, and independent refund and provider reversal outcomes.

### Profiles

Commerce is off by default. `commerce` serves payments, Premium, order reads and signed Stripe webhooks. It needs `STRIPE_SECRET_KEY` with a test-mode key, `COMMERCE_WEBHOOK_SECRET` and `GATEWAY_COMMERCE_SECRET`, and refuses to start without them. It also asks Stripe for the account at startup. The read-only lookup retries transient connection failures, HTTP 429 and server errors up to four attempts with bounded timeouts. Commerce still refuses to start if the lookup fails. Set `STRIPE_PUBLISHABLE_KEY` too, or the card form cannot load. In this profile, a disabled Provider Kafka link returns 503 from `POST /booking-quotes` and never substitutes a fixture. An enabled link selects the real Provider exchange and fails closed until the consumer is ready. Premium still charges a Stripe test card. Bookings accept only a card form token here. The local relay does not run in this mode. Customer notices stay in the outbox until `COMMERCE_NOTICES_ENABLED=true` sends them to the [Notification Service](../notification-service/Delivery-flows.md#commerce-notices). `MEMBERSHIP_ACTIVATED` has no notice, because checkout already shows it.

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

### Escrow steps and hotel accounts

A booking payment moves in separate steps. Each step has its own action and result:

1. **Hold, then collect.** Commerce asks Stripe to hold the money (`authorizedAt`), then collects it while the quoted price is still valid (`capturedAt`). If the price has expired or has less than 10 seconds left, it cancels the hold and nothing is collected. If a reply is lost, the hold is saved and scheduled reconciliation finishes it. Premium is not escrow and is collected at once.
2. **Release.** When the owner approves, Commerce transfers the money to the hotel's Stripe connected account (`releasedAt`). The customer's `BOOKING_CONFIRMED` notice does not wait for this. It is recorded as soon as the owner's approval of a paid booking is accepted, so a hotel without an account does not delay it. While a confirmation is being sent, a cancellation request waits up to about two seconds. It is then accepted either before the confirmation, which is not sent, or after it. The Notification Service also ignores a confirmation that arrives after the cancellation of the same booking.
3. **Take back.** A refund after release refunds the customer and reverses the hotel transfer as two independent actions. In the sandbox this also worked after the hotel's bank payout: Stripe let the hotel's balance go below zero, and the platform carries that debt until later transfers cover it.
4. **Bank payout.** After the check-out date (UTC), Commerce asks Stripe to pay the hotel's bank (`paidOutAt`). Only `paid` counts as done. A bank can still return a paid payout some days later. Commerce does not read it again, so check returned payouts in the Stripe Dashboard. Set `COMMERCE_PAYOUT_WAIT_FOR_CHECK_OUT=false` only to demonstrate a payout before the stay ends.

Each request is sent once. After a lost reply Commerce only looks the action up by its ID and never sends it again. When Commerce can prove nothing was sent, for example because the hotel has no account yet or its balance is not available yet, the action goes back to `READY` and is tried again after at least a minute, with a new Stripe idempotency key, because Stripe replays a stored refusal for a reused one.

A lookup reads the hotel's complete Stripe history, page by page. Exactly one match settles the action. None, several, or an unreadable page leave it pending. A payout whose Stripe ID is already saved is read directly. Before a step counts as done, the amount, currency and hotel account that Stripe reports must match the original charge or transfer. They are saved in the `moved_*` columns of `commerce_settlement`. A mismatch stays pending for a person.

Each hotel needs a **test-mode** connected account with the `transfers` capability active, in the currency the platform's charges settle in, and with a **manual payout schedule**. With an automatic schedule Stripe empties the balance first. An Australian Stripe account settles US dollar charges in Australian dollars, so Stripe transfers, reverses and pays out the converted amount. Each Stripe object keeps the order's own amount and currency as metadata. The customer's refund stays in the order's currency, so an exchange rate change between payment and refund falls on the platform.

Commerce checks both transfer and bank payout capabilities and the manual schedule before each release. A provider normally gets its account through [payout setup in the Provider Portal](../../verification/commerce-provider-kafka.md#payout-accounts). Only an operator may replace a closed or restricted account after the review under [#474](https://github.com/ISYS3462-Squad10HN/customer/issues/474). An operator can link an account by hand after Commerce has started once on a new database:

```sql
insert into commerce_hotel_account (provider_id, connected_account)
values ('<provider UUID>', 'acct_...')
on conflict (provider_id) do update set connected_account = excluded.connected_account;
```

Do not add the row before the first start: Commerce refuses an unmarked database that already holds Commerce records. To list actions that are still waiting to be sent, or that Stripe refused:

```sql
select s.action_id, s.operation, s.status, s.checked_at
from commerce_settlement s join commerce_payment p on p.id = s.payment_id
where s.status = 'READY'
   or s.status = 'FAILED' and (s.operation = 'REVERSAL' or s.operation = 'PAYOUT' and p.status = 'RELEASED')
order by s.checked_at nulls first;
```

Commerce never sends a refused payout or reversal again. It logs an error once, and a person settles it with the hotel.

A collection that took too long can still finish after the price expired. Commerce then keeps the evidence, logs an error and creates no booking. The customer has been charged, so a person must refund the payment in Stripe. To list these payments:

```sql
select id, provider_reference, reconciliation_capture_at from commerce_payment
where purpose = 'BOOKING' and status = 'PROCESSING' and reconciliation_capture_at is not null;
```

### Settlements that need a person

Commerce looks up pending refunds, releases, reversals and payouts every 30 seconds, up to 50 least-recently-checked actions per pass, also while new checkouts are paused. At the first check after 24 hours, an action that is still pending, or still cannot be sent, is flagged once for a person, and automatic reconciliation continues on the original action. A payout that Stripe has accepted is only in transit, so it is flagged after 7 days instead. Commerce keeps reading it after that. The 24 hours only start an investigation. They are not a refund SLA and never allow another refund or transfer.

When the 24 hours start (`pending_since`):

- **New refund:** when Commerce first saves it as pending. Later checks never reset it.
- **Already pending before V16:** when the V16 migration runs, because its real age is unknown.
- **Release saved before V18, never sent:** V18 makes it ready to send. If its booking is already being refunded, Commerce closes it unsent and tells the provider that nothing needs to be taken back.
- For a pending refund saved without a timestamp by an older worker, the clock starts when either the next startup backfill or the first reconciliation sets `pending_since`, whichever comes first. Later restarts and lookups preserve that time.

Who checks the list: a primary and a backup person, named on [#78](https://github.com/ISYS3462-Squad10HN/customer/issues/78#issuecomment-8081584398) with the state of their agreement.

- Check once a day and after every Commerce restart.
- At a handoff, the person leaving names the refunds that are still open. The person taking over checks the list right away.
- Record who checked which action and when in the restricted operations record.

The flag and its log entry send no alert, so these checks are the only way a person learns about an overdue action.

Use a read-only, authorized database session; the queue remains available even after restart/log loss. Do not paste identifiers or payment evidence in public issues or ordinary logs.

```sql
select s.action_id, s.operation, s.original_reference, p.processor_account, p.currency,
       p.amount_minor, s.pending_since, s.flagged_at
from commerce_settlement s join commerce_payment p on p.id = s.payment_id
where s.status in ('PENDING', 'READY') and s.flagged_at is not null
order by s.flagged_at, s.action_id;
```

1. Verify the durable owner-authorized action, original request/operation key, original captured payment, processor account, full amount and currency against the restricted records. Only use that account and payment's complete, paginated processor history (including pending, failed and unmatched refunds); any failed page or unknown scope means **stop and escalate**, not absence.
2. If exactly one verified refund already matches the original action and terms, leave it to normal reconciliation. A pending refund remains pending; a proven final result completes the same action. If multiple, unmatched, mismatched, missing or ambiguous results exist, record evidence and escalate to the authorized operator plus payment owner. Never add or change metadata on an unmatched refund based on proximity, and never issue another refund merely because search returns none.
3. An absent result is not evidence that the original request never executed, particularly outside the processor's idempotency retention. Keep booking/payment state unchanged and continue original reconciliation. No manual refund, off-platform compensation, or SQL update is authorized by this flag. Only a separately reviewed explicit owner decision, complete processor confirmation and exclusive action-level control with reconciliation can authorize a new send, if safe at all. It must use the original stable action/operation key (`refund-ACTION_ID`) and recorded decision with duplicate prevention; never invent a new effect/key or rely on an expired idempotency key as proof. If concurrent reconciliation could complete the action or any precondition is uncertain, stop. No tool exists for a manual reissue or for closing a case with an unmatched refund, so such a case stays on the list.
4. Reconcile the operation outcome and booking separately; preserve evidence, keep the same action, and route unresolved cases through the owner. Record the incident/approval privately; publish only safe outcome/action status, not processor responses, tokens, payment identifiers or customer details. Logs use an action ID and safe error category only.

No actual Stripe operation, notification, or operator rota is proven by the local fixture. Both people must confirm on #78 before the team enables this or claims acceptance.
