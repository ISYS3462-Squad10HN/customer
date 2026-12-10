# Trips local fixture (#99)

This example uses synthetic data only. It does not sign in, capture a payment, cancel a reservation or contact Commerce, Reviews or PP. The main application and shared style files are unchanged.

## Run

From `apps/web` using the repository's Node 24 and lockfile:

```sh
npm ci
npm run dev
```

Open `/examples/trips/` on the Vite development server. Use Menu to show or hide the example sidebar, switch fixture scenarios, or simulate a provider confirmation. Refresh the same order or booking list to see the changed reservation state with the payment still captured. The menu and palette are a design option, not a proposed global styling change. Other navigation entries are placeholders and do not pretend to open implemented features.

## Review checklist

- Desktop and narrow mobile (360px and 1280px): group buttons, native booking table, stacked mobile state labels, persistent top bar and collapsible sidebar. Check zoom/reflow, visible focus, keyboard access to Load more, focus on the persistent Order details heading when refreshing or retrying, and focus after closing order details. Check that an unauthorized or missing-order response clears the old booking. Refresh, retry and Load more move focus to the affected group or recent-updates heading before controls disappear; a session refusal moves focus to My Trips.
- Switch groups or replace the service while a page request is pending; old rows, cursors and callbacks must not affect the new source. Keep the authenticated route keyed by session identity even when a transport instance is reused. Repeat an opaque cursor and confirm duplicates do not produce duplicate rows. Retry after an unavailable result without changing the original group/cursor. The reviewed Tokyo checkout-boundary fixture has five active bookings; verify the three pages contain 2, 2 and 1 rows and end without a repeated cursor.
- Open a CP order with no provider booking ID, refresh a simulated confirmation, and observe that capture and confirmation remain independent. Inspect rejected/refund-pending and cancelled/refund-failed rows. No second-charge action is shown.
- Empty, unavailable and unauthorized fixtures must differ. A not-owned/missing order must not disclose whether another customer's order exists.
- Pending and Active takes precedence for paid ongoing stays, including reviewed or unreviewed stays on their checkout date. The checkout date is inclusive in the property's authoritative local time zone. After that date, confirmed unreviewed stays move to Not Reviewed and reviewed stays to Past. Verify immediately before and at the next local midnight (Tokyo/Seoul: 15:00 UTC on the checkout date). The fixture simulates Commerce with explicit property zones and a fixed clock; it never uses the customer's browser clock. A date passing alone cannot make a pending reservation confirmed, cancelled or reviewable.

## Integration remaining

- SCAFFOLD [Phong / mpe1903] implement authenticated shared HTTP GET and signed-in route. Inject `createBookingService(authenticatedGet)` into `TripsPage`; mount with a key that changes on session identity changes and keep the injected service stable for that session. Handle 401 centrally and never trust IDs as authorization. The authenticated transport must use bounded, cancellable reads and must not automatically issue a payment action. The feature treats unexpected gateway 403 on a group read as access denied; on a known-order read it uses the same unavailable-order message as 404.
- SCAFFOLD [Khôi / khoile4058565] implement shared `usePagedResults` (#116). Replace the temporary Trips-specific coordinator with the shared hook; preserve the `BookingPageRequest` loader and the independent Trips rendering. Do not create a second shared paging abstraction.
- SCAFFOLD [Vinh / Vinhle1710] and [Nam / ncpz] align Commerce and the pinned contract with the Trips owner's grouping decision below; agree the fresh-session recovery proposal below and confirm access to cancelled/rejected orders and payment detail recovery. The optional `recent` adapter is intentionally not mapped to an invented HTTP endpoint. `GET /bookings/{bookingId}` already reads the CP order even when PP identity is absent. The current browser Booking DTO does not establish an authoritative property time zone or current review eligibility.
- SCAFFOLD [Hùng / s4045608] connect authoritative review eligibility under #88/#100 and cancellation/refund actions under #86. An available date or an absent review ID alone cannot authorize review creation. A 202 cancellation response is only submission acknowledgement. Notification-triggered refresh and payment detail retrieval need the agreed interfaces; the present code reads the status in the booking DTO.

## Commerce recovery acceptance (Vinh's review of #166)

The pinned browser contract allows authenticated reads of known CP order and payment IDs: `GET /bookings/{bookingId}` and `GET /payments/{paymentId}`. The booking ID is available before PP acknowledgement; it is not the owner reservation ID. The booking DTO does not expose a payment ID. The Trips adapter does not send checkout requests or fabricate a recent-orders endpoint.

Required integration cases (not demonstrated by these fixtures):

1. Under #96, persist an original checkout attempt, lose its browser response after submission, then replay `POST /bookings` with the original Idempotency-Key and unchanged payload. Recover the same bookingId and paymentId even if the quote has since expired or been superseded. Read both owned resources and verify one capture, one order and no duplicate reservation request. A changed body with the same key must conflict. The checkout owner must provide the replay and durable-attempt evidence; Trips consumes the recovered IDs.
2. In a new authenticated session without the old key or IDs, verify that the three groups do not imply complete recovery of unresolved orders. The production adapter must not supply the synthetic `recent` loader. Show the recovery limitation, avoid offering another payment action, and retain the original attempt's unknown status until Commerce can resolve it. No generic fresh-session discovery endpoint is pinned.
3. With a second authenticated account, request the original booking and payment IDs and replay the original checkout attempt. Verify no owned resource or attempt details are disclosed, including on errors. A missing and a foreign booking must have the same customer-visible unavailable-order message. Test authorization at the gateway/Commerce boundary, not just the frontend stub.

Trips owner decision: Pending and Active takes precedence for ongoing paid stays, and checkout is inclusive in the property's local zone. The example and boundary tests implement this rule. Commerce must apply the same mutually exclusive grouping before pagination; Vinh/Nam coordination and contract confirmation remain outstanding. This is not a change to the PP/PMS wire contract or a team-wide sign-off. Review eligibility remains separately authoritative under #100.

### Fresh-session recovery proposal

[Vinh's follow-up on #166](https://github.com/ISYS3462-Squad10HN/customer/pull/166#issuecomment-7555119953) proposes a separate authenticated Commerce read of the signed-in customer's unresolved checkout attempts from the durable attempts store (#28/#96). Return stable CP order and payment IDs and the current status when known. Derive ownership from the authenticated session; never accept a browser-supplied customer ID as authority. Keep Stripe references, replay/idempotency keys and payment credentials server-side. Unknown capture remains checking/processing, not failed. The read must not initiate another capture, reservation request or refund.

This is a browser-contract proposal for Vinh and Nam to agree through [API Contract #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11), not a pinned endpoint or response schema. The three Trips groups stay unchanged. `createBookingService` exposes only the existing grouped and known-order reads; `recent` remains fixture-only. Keep the fresh-session warning until the agreed read is available and verified.

For the future integration, test customer isolation and absence of payment credentials or replay keys in returned data, recovery of the same IDs after losing checkout context, unknown capture staying in processing, and a transition to an authoritative result without another payment action. Clarify whether the proposed lookup also includes rejected or cancelled orders with outstanding refunds, or whether those need a separate owned history path. A resolved checkout must not disappear from all customer-accessible views.

## Verification

Run `npm run format:check`, `npm run lint`, `npm run typecheck`, `npm test`, `npm run build` and `npm run coverage` with Node 24. Record the exact tested commit, browser widths and keyboard results. Fixture, static-render, focus-callback and mocked hook tests are not evidence of live Commerce or PP or browser focus. Run the keyboard checklist in a real browser and verify the integrated authenticated route; do not mark #99 Done until the linked acceptance and deployment evidence is complete.

References: [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99), [#28](https://github.com/ISYS3462-Squad10HN/customer/issues/28), [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116), [M2 C4 views](../../../../docs/design/M2-C4-Views.md), [web checklist](../../../../docs/M2-Web-Standard.md), [pinned OpenAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml), [pinned AsyncAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-provider.asyncapi.yaml). CP-SRS v1.2 CP-BOOK-S02 and CP-MONEY-U02; Common Requirements v1.1 FE-M02/M03 and FE-U01/U02. PMS Proposed 0.1 remains provisional; no partner contract changes are made.
