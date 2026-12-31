# Commerce local rehearsal

Use [RoomScanner on localhost](http://localhost:3000) and sign in with a local Identity account. The banner should say **Local demo · No real charges**. Use two accounts to check that orders and membership stay separate. Keep this build on loopback.

The demo uses Phong’s [Identity service](../services/identity-service/README.md) unchanged. The gateway checks the Identity token’s issuer, expiry, customer role and Redis revocation. It replaces incoming customer and gateway headers and removes the bearer token before forwarding to Commerce. Commerce requires one canonical customer ID and the private gateway credential. If Redis cannot verify a session, the gateway returns 503.

Keep these routes on loopback. Before any deployment, enable HTTPS at the ingress. The gateway also routes registration, activation and password reset, but this stack sends no email, so an account registered in the browser stays inactive. The [gateway](../infra/api-gateway/CONTEXT.md) limits `/api/auth` to 10 requests a minute per address and answers 429 beyond that. The demo raises this to 120, because its setup scripts poll and sign in from one address.

## Recovery checks for #83, #90, #96 and #174

Use the [checkout OpenAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/9b593e77e0f1cdddf1d11d3ab44b836abb19a47a/API%20contracts/customer-portal.openapi.yaml), [local booking AsyncAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/9b593e77e0f1cdddf1d11d3ab44b836abb19a47a/API%20contracts/customer-provider.asyncapi.yaml) and [PMS Part 4](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264a885acca89a66e044625f4c0b3e548a/technical-documents/pms-contract/04-payment-operations.md) separately. Payments use the local ledger or the optional Stripe sandbox. Partner traffic stays simulated.

- Lose a quote refresh response. Retry or reload. The same key and request must retrieve the replacement. Payment stays locked until the customer accepts again.
- Lose the checkout response. Reload and follow **View order status**. Check the original CP order and one payment request. A `202` alone does not prove capture or reservation.
- Simulate a restart before the processor send claim. Only an expired, demonstrably unsent attempt can release the intent for a new quote. A sent attempt stays pending on an empty lookup, even after 24 hours. The demo checks up to 50 due attempts every 30 seconds, with at least 60 seconds between lookups. A send marker without a processor record still needs definitive evidence; never resubmit on that basis.
- For local stays, a verified 14:59:59 capture delivered at 15:05 can dispatch once for a 15:00 expiry. A 15:00 capture cannot. For Premium, missing or future processor time must leave the event retryable and membership unchanged. Verify one activation, no booking command and no additional year on replay.

Run `mvn -B -ntp -pl services/commerce-service -am verify` and `npm --prefix apps/web run test -- CommercePortal.test.tsx` from the repository root. These exercise the local ledger, embedded PostgreSQL and browser fixtures, not deployed services.

## What to try

| Customer issue | Browser rehearsal | Simulated dependency |
| --- | --- | --- |
| [#83](https://github.com/ISYS3462-Squad10HN/customer/issues/83), [#174](https://github.com/ISYS3462-Squad10HN/customer/issues/174) | Search Tokyo or Seoul, select a room, review dates, guests, quantity, total, discount and expiry. Change the price and accept again. | Discovery supplies sample inventory. New JP and KR quotes use the listed USD nightly rate in cents. Premium receives a fixture discount on local rooms. |
| [#96](https://github.com/ISYS3462-Squad10HN/customer/issues/96) | Choose Approved, Declined, Pending confirmation or Lost response. Recover the existing order from [Trips](http://localhost:3000/trips). | A local ledger records authorization and capture separately. Only capture verified strictly before quote expiry starts the booking. A late callback for an on-time capture recovers the original order; late or unknown capture timing leaves it pending without a new charge, reservation or automatic refund. |
| [#93](https://github.com/ISYS3462-Squad10HN/customer/issues/93) | Use the demo controls to confirm, reject or cancel on behalf of the provider. Send a guest cancellation from order details. | The simulated provider accepts eligible guest cancellations. The browser has no real receptionist privileges. |
| [#80](https://github.com/ISYS3462-Squad10HN/customer/issues/80), [#78](https://github.com/ISYS3462-Squad10HN/customer/issues/78) | Open **View payment details** before approval, after approval and after cancellation. Compare the payment ID, amount captured, provider release and customer refund. | Provider recovery has its own ledger entry. The ledger simulates a bank payout after check-out. It is not evidence of a real payout. |
| [#90](https://github.com/ISYS3462-Squad10HN/customer/issues/90) | In [Premium](http://localhost:3000/account/premium) choose **Buy Premium**, simulate a decline, retry and confirm the USD 100 annual purchase. | Signed local success events activate membership. No auto-renewal. Keep a Standard account available if you want to repeat the decline demo. |
| [#76](https://github.com/ISYS3462-Squad10HN/customer/issues/76), [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203) | Open the [Hanoi partner stay](http://localhost:3000/checkout?partner=hanoi) and follow the steps below. | One example owner collects payment and handles refunds. No local charge or local discount applies. |

## Hanoi owner checkout

The owner fixture uses its simulated payment instant for `paid_at`. Unlike local capture, an owner payment exactly at expiry is in time. A later payment is rejected. A manual completion after `REFUND_FAILED` is final across restarts. This is a fixture transition, not a new CP refund. `PartnerCheckoutTest` exercises it directly; the browser does not simulate the operator's manual action.

1. Choose dates and one or two guests per room. The indicative rate is USD 50. Check the owner's USD 55 nightly quote, 15-minute expiry and cancellation policy. A quote does not reserve a room.
2. Replace the quote. The earlier order remains visible under [Partner stays](http://localhost:3000/trips?partner=all) and cannot be paid. Once paid, a quote cannot be replaced.
3. Accept the new terms, select **Simulate a lost booking reply** and simulate payment. Reload the page. The status should show payment received with the reservation still unverified. Use **Simulate booking reply**, then **Simulate owner confirmation**.
4. Expand **Booking references** to compare the original order, partner relay and owner reservation. Cancel before check-in. Check that the reservation shows cancelled while the owner refund is pending. Simulate a refund or failure and reload. Sign in as the other account to check that the order stays private.

The [API contract snapshot](https://github.com/ISYS3462-Squad10HN/api-contract/tree/cb5fcd8) and [PMS decision #14](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/14) inform this rehearsal. [PMS Part 4 (#16)](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/16) merged at `bda8dc2`; reciprocal runtime behavior is not yet verified. The local `/api/demo/partner` routes and replacement rules are fixture choices. They do not publish a new shared contract. Before connecting a real owner, both sides must verify payment and re-quote races, status recovery and refund reconciliation against the merged contract.

Run from the Customer repository root in PowerShell with Docker Desktop using Linux containers. Allow ports 3000, 8080 and 8761 on loopback. The demo project uses its own database volumes and fixture images. Stop any previous RoomScanner stack using those ports first. Leave other projects alone.

## Verify mock partners over Kafka

Keep `COMMERCE_RELAY_ENABLED=true` for this rehearsal. Leave the [Provider Portal](commerce-provider-kafka.md) and [PMS](commerce-pms-kafka.md) links off, because they replace these mocks. The local broker carries outbox IDs on `roomscanner.cp.commerce.local`. No shared-squad credentials or partner topics are used. The catalogue and local price quote remain fixtures.

1. Book a Tokyo stay. Wait for provider approval to become pending, then request cancellation. Check Trips after a reload. The Provider Portal mock should acknowledge creation, then cancellation. Only the final decision authorizes a refund.
2. In Hanoi, accept the quote, select **Simulate a lost booking reply**, and pay the owner. Reload the pending order. Resolve the booking, confirm, cancel and simulate an owner refund. Verify that no CP payment exists for this order.
3. In the Commerce database, check the following read-only query. Substitute the order ID from Trips. Each PMS request should match a reply and two broker receipts. Quotes use the room ID as the key. Later messages use the local order ID.

```sql
SELECT q.kind, q.aggregate_id, r.aggregate_id = q.aggregate_id AS same_key,
       q.published_at, qi.received_at, r.published_at, ri.received_at
FROM commerce_outbox q
JOIN commerce_outbox r ON r.kind = 'PMS_REPLY' AND r.dedup_key = q.dedup_key
LEFT JOIN commerce_inbox qi ON qi.source = 'local' AND qi.event_id = q.id::text
LEFT JOIN commerce_inbox ri ON ri.source = 'local' AND ri.event_id = r.id::text
WHERE q.kind <> 'PMS_REPLY' AND r.payload->>'orderId' = '<order-id>'
ORDER BY q.id;
```

An unanswered request returns `PARTNER_PENDING` after ten seconds. Check Partner stays before retrying. The same account, key and request recover the same command. The mock uses local durable redelivery. The external PMS envelope, retry schedule and operator replay remain separate integration checks.

## Stripe test mode (optional)

Without a key, payments use the local fixture ledger. To charge a Stripe **test-mode** account instead, add `STRIPE_SECRET_KEY=sk_test_…` to the ignored `infra/.env.dev`. Commerce refuses live keys. The payment choices map to Stripe test cards: Approved and Lost response use `pm_card_visa`, Declined uses `pm_card_chargeDeclined`, and Pending confirmation uses `pm_card_authenticationRequired` until the provider control confirms it. Booking money is first held and then collected. Refunds go to Stripe. Provider release, its reversal and the bank payout need a test-mode connected account for the hotel ([setup](../services/commerce-service/CONTEXT.md#escrow-steps-and-hotel-accounts)); without one, the release waits.

To show Stripe's own card fields in Checkout and Premium, also add the matching `STRIPE_PUBLISHABLE_KEY=pk_test_…`. It is public, but Commerce serves it only with a test secret key. The fields replace the simulated choices: pay with `4242 4242 4242 4242` (approved), `4000 0025 0000 3155` (bank check) or `4000 0000 0000 0002` (declined), any future date and any CVC. The browser sends only a one-time confirmation token. After a bank check, Commerce reads the outcome from Stripe. If the form can't load, nothing is charged and the page offers a retry.

The default Commerce networks are internal. Include the optional overlay below to give Commerce outbound access without publishing a service port. Each Commerce database belongs to one payment processor and account. Commerce refuses to start if you add, remove or change the Stripe account on a database already in use, or if an older demo database holds data. Start a separate Compose project with new volumes instead (`docker compose -p <new-name> …`), and keep the old volumes if you still need their orders.

To receive Stripe's own webhooks, run `stripe listen --events payment_intent.succeeded --forward-to localhost:8080/api/webhooks/payments/stripe` and set `COMMERCE_WEBHOOK_SECRET` to the `whsec_…` value it prints. That value is an endpoint signing secret, not the account key. With the test key exported and `RUN_STRIPE_SANDBOX=true` set explicitly, `mvn -B -ntp -pl services/commerce-service -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=StripeSandboxTest test` checks hold, collection, cancelled hold, decline, completion, refund and idempotency against the sandbox; normal builds skip it. Set `STRIPE_TEST_HOTEL_ACCOUNT=acct_…` too to check the hotel transfer and its reversal.

## Premium payment confirmation

Premium requires a [signed payment success event](https://github.com/ISYS3462-Squad10HN/api-contract/blob/65f71cf8db7390f43c192e1b024e1037ef04a35e/API%20contracts/customer-portal.openapi.yaml#L563-L591). For Premium with hosted fields, the webhook listener is required. Start it first, set the matching endpoint secret and recreate Commerce with that configuration before accepting any card. A successful browser check keeps the original payment pending until Commerce verifies the event. If delivery fails, redeliver the original event through the configured test endpoint and check membership status. Never start a replacement charge for that attempt. The local simulator sends a signed synthetic event.

## Start and stop

Use PowerShell 7.4 or newer from the repository root. [Generate local settings](commerce-env.ps1) once per checkout. This appends missing keys to the ignored `infra/.env.dev` and preserves existing values. Keep that file private. Use independent random values for the Identity sealing and access keys, Redis reader, gateway credential and webhook key. The generated webhook key only signs fixture events.

```powershell
pwsh -NoProfile -File verification/commerce-env.ps1
$dc = @('compose','--env-file','infra/.env.dev','-f','infra/compose.dev.yml','-f','infra/compose.commerce-demo.yml')
# Only for Stripe test mode, uncomment the next line before starting the demo.
# $dc += @('-f','infra/compose.stripe-test.yml')
docker @dc config --quiet
docker @dc up -d --build web identity-service commerce-service api-gateway
docker @dc ps -a
pwsh -NoProfile -File verification/commerce-accounts.ps1
pwsh -NoProfile -File verification/commerce-data.ps1
```

The `identity-db` job creates two private shard databases and runs the Identity migrations for the directory and shards. The [account check](commerce-accounts.ps1) waits for Commerce and the gateway’s Identity route. It registers two synthetic accounts through the private Identity endpoint. Since local Identity has no mail delivery, the check marks each newly registered fixture active in its own shard, consumes its activation record and removes its pending email. It leaves existing accounts and passwords unchanged.

Sign in as `guest-a@example.test` (Japan, shard A) or `guest-b@example.test` (Korea, shard B). Find the matching `DEMO_PASSWORD_A` or `DEMO_PASSWORD_B` in the ignored file. Use localhost in the browser so the Secure refresh cookie works. The script signs in through the gateway, reads the customer’s membership, signs out and checks that the same bearer now gets 401. If Eureka is still discovering services, wait for registration and rerun the check.

The [data smoke check](commerce-data.ps1) uses guest A by default. Set both `DEMO_EMAIL` and `DEMO_PASSWORD` in the shell environment to use another activated fixture. Both checks accept `-Project <compose-project>` for an isolated rehearsal with the same environment file. The smoke check verifies Kafka TLS and bootstrap, PostgreSQL isolation from the Identity directory and shards, and authenticated Redis access with the cache eviction policy. It checks anonymous requests and forged customer headers, signs in, requests an unpaid Hanoi quote twice with the same key and verifies one Kafka exchange with no CP charge. The quote remains in the customer’s history. The check signs out only its own session. Use `docker @dc stop` to pause the project without removing data.

Compose checks the Kafka certificate before starting the bootstrap job. Commerce waits for the bootstrap job to exit successfully, PostgreSQL and its Redis instance to become healthy, then reports its own readiness through `/actuator/health/readiness`. Keep the original ignored environment and Kafka TLS directory with existing volumes. An empty replacement environment can invalidate database and broker access.

## Local booking walkthrough

1. Open [the web app](http://localhost:3000). Search Tokyo for two adults, one room and a future two-night stay. Open a room, continue by keyboard, sign in with the first account and reload the returned checkout.
2. Accept the displayed total and simulate a price change. Check that payment stays disabled until you accept the new total. Verify a Seoul quote uses the listed nightly USD rate times nights and quantity, less any displayed discount ($45.50 for three nights and two rooms is 27,300 cents before discount). A later refund must match the captured currency and amount. These are synthetic prices, not a live FX conversion.
3. Pay using the successful test option. Copy the CP order ID on the owned Trips detail. Simulate provider confirmation and reload. The same ID, hotel and payment state should remain visible. Submit cancellation, then check for a refund. The provider reservation ID is separate.
4. Repeat with a lost payment response. Reload Trips. If the ledger lookup has not already recovered the payment, choose **Check payment in Checkout** and confirm the original test payment there. Return to the same CP order and simulate provider rejection. Check for one capture, one booking command and one refund. Unknown outcomes stay pending. Sign out and open the previous detail as Guest B to verify ownership checks.
5. Open [Premium](http://localhost:3000/account/premium) with a Standard account for a purchase or a Premium account to inspect the existing expiry. Verify the active expiry, a single successful membership payment and no extra booking.
6. To rehearse a market outage set `$env:FIXTURE_OUTAGE_MARKET='JP-TYO'` and run `docker @dc up -d --no-deps discovery-service`. Wait until Seoul search returns results; the fixture must register again first. Check Tokyo search and room detail, then Seoul room detail. Clear the override with `Remove-Item Env:FIXTURE_OUTAGE_MARKET` and repeat the command and the wait to restore Tokyo.

## Repeatable checks

Use Java 25, Maven and Node 24. Run the browser checks after the build. The normal CI checks still apply.

```powershell
mvn -B -ntp -Pengineering-format spotless:check verify
Push-Location apps/web
try {
  npm ci
  npm run format:check
  npm run lint
  npm run build
  npm run coverage
  $env:VITE_COMMERCE_DEMO='true'
  npm run build
  npm run coverage
} finally { Remove-Item Env:VITE_COMMERCE_DEMO -ErrorAction SilentlyContinue; Pop-Location }
node --test verification/frontend-smoke.test.mjs
node verification/frontend-smoke.mjs apps/web/dist
```

For the separate signed-out build check, run `npm run build` with the demo flag unset, then `npm run preview -- --host 127.0.0.1`. Opening `/checkout?partner=hanoi` should show a sign-in link and make no fixture requests. The shared portal's [standalone preview](../apps/web/src/app/CONTEXT.md) has example suggestions and account switching. Keep that preview separate from the Commerce stack.

## Integration with the shared portal

On 16 Dec 2026 the local `dev/commerce-m2` branch advanced from `ec206be` to [main at a1c0799](https://github.com/ISYS3462-Squad10HN/customer/commit/a1c0799a9f91360c56abed6f9501d0dd12337fef). The working changes include the following open PRs' frontend work. No PR was merged on GitHub.

| Source | Integration decision |
| --- | --- |
| [#223](https://github.com/ISYS3462-Squad10HN/customer/pull/223) at `8be98c7` | Keep the shared CustomerPortal, login boundary, Trips provider and Inbox. Allow demo-only page overrides and order actions. Load Commerce only when the demo build flag is true. |
| [#225](https://github.com/ISYS3462-Squad10HN/customer/pull/225) at `e4632cc` | A catalogue count cannot establish availability. Shared listings show the listed count without a local checkout link. The Hanoi rehearsal remains a separate entry. |
| [#212](https://github.com/ISYS3462-Squad10HN/customer/pull/212) at `1266990` | Search displays day/month/year when the date fields are unfocused. Booking requests keep ISO dates. |

The working changes apply cleanly to that main revision. Recheck after other PRs land. Direct three-way comparisons with the open branches still overlap in the portal entry and route registration (#223 and #193), shell notices (#209) and Java formatting (#167). Keep the shared routes and the demo gate when reconciling the entry. The #167 quote policy matches after ignoring comments and whitespace. The #192 claim policy and tests match exactly.

## Evidence boundaries

On 16 Dec 2026 the integrated worktree passed 156 Java tests across all eight modules, including 51 Commerce and 31 Discovery tests. The normal and demo builds each passed 394 frontend tests with 96.98% line coverage. Spotless, Prettier, lint, TypeScript, both builds, three frontend smoke tests and the local artifact scan passed. The ordinary build showed the signed-out checkout guard with no demo requests. The Docker demo served `index-_m9MLbHP.js`, matching the tested demo build. These checks cover the local working changes on `a1c0799`. They do not establish staging, partner or payment processor acceptance.

Browser checks against the local Docker stack used Chromium at 1280 × 920, 390 × 844 and 360 × 844. A read-only PostgreSQL check confirmed capture, dispatch and settlement counts. The standalone portal preview also passed Trips, Back, Inbox, keyboard navigation to Seoul search and role changes at 320, 360 and 1280 pixels.

| Scenario | Observed result |
| --- | --- |
| Tokyo, two nights, price change and confirmation | Re-acceptance required. One authorization, capture and booking command for USD 131.00. The receipt matched the full refund after cancellation. Release, refund and transfer reversal all succeeded. |
| Historical Kyoto search and Seoul checkout (previous KRW fixture) | Kyoto returned rooms. A declined Seoul payment produced zero captures and zero booking commands. A lost response recovered the original order after reload. One capture and booking command, then one KRW 207,200 refund after rejection. |
| Hanoi owner checkout | Keyboard sign-in, replacement, lost reply, reload, confirmation, cancellation and owner refund kept the replacement order ID. The earlier order was superseded. Neither order had a CP payment. |
| Home through provider cancellation | Keyboard search and return from sign-in preserved the February dates. Offline payment was blocked. A pending payment recovered on the same order. Provider cancellation refunded USD 116.00 and reversed the release. The other guest received 404 for the order. |
| Shared catalogue | A browser fixture returned three listed rooms. The page displayed the catalogue warning and offered no local room booking link. |
| Premium | Two tabs recovered the same payment ID. After decline both showed the verified result. Guest A remained Standard after reload and retry with a new payment ID. Guest B showed the existing active expiry. Successful activation and duplicate callback handling were tested in Commerce. |

The signed Testing stand-in stages a reader-only image before its separately approved [USD cutover](../infra/testing-cd/provider/README.md#quote-currency-cutover); this local Commerce demo needs no broker cutover.

The KRW amounts and screenshots in this historical run predate the USD fixture. They are evidence of that run, not expected prices for new bookings. The portal still understands an already accepted KRW quote and its original refund; no stored transaction is converted.

The 14 Dec 2026 local run used the uncommitted integration worktree based on `ec206be63433e7d5739cda0082990563902a5865`. The build passed 48 Commerce, 31 Discovery and 3 gateway Java tests, and 301 frontend tests in each build mode. Browser checks covered keyboard sign-in, refreshed quote acceptance, history, account change, a room outage, mobile KRW display and Premium activation. The final Checkout recovery run kept CP order `01a273d7-5666-70d4-b734-99a96c238612` through reload and refund. PostgreSQL showed one capture, one booking command, one simulated owner order and one refund. A separate restart and broker pause confirmed the original attempt could be recovered and the queued booking dispatched after Kafka resumed.

That historical run used a local browser session, a Discovery test catalogue, a synthetic payment ledger, signed fixture callbacks and a simulated provider. The current demo can also use Stripe test mode. Notification records stay local. Email and hotel payouts remain unverified. Keep simulated outcomes confined to this overlay.

For sandbox or staging evidence, record the exact reviewed revisions, identity integration, test processor account, signature verification, matching amount and currency, recovery after response loss and a single provider-side booking or refund. Premium proof is separate. Real partner acceptance requires the agreed contract revision, onboarding and a coordinated run with the partner. Live PMS traffic stays disabled. The pinned Proposed 0.1 files remain unchanged.
