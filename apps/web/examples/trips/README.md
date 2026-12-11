# Trips local fixture (#99)

This example uses synthetic data only. It does not sign in, capture a payment, cancel a reservation or contact Commerce, Reviews or PP. The main application and shared style files are unchanged.

## Run

From `apps/web` using the repository's Node 24 and lockfile:

```sh
npm ci
npm run dev
```

Open `/examples/trips/` on the Vite development server. Use Menu to show or hide the example sidebar, switch fixture scenarios, or simulate a provider confirmation. Refresh the same order or booking list to see the changed reservation state with the payment still captured. The menu and palette are a design option, not a proposed global styling change. Other navigation entries are placeholders and do not pretend to open implemented features.

## Shared portal fixture and integration

The second entry mounts Trips in Khôi's merged `App` and `PortalPages` interface from #173/#178. Use it to review the shared header, access states, URL handoff and history together:

```sh
npm run dev -- --config examples/trips/vite.portal.config.ts --host 127.0.0.1 --port 5174 --strictPort
```

Open `/trips`. The explicitly selected development config serves the synthetic portal entry for Trips deep links, sign-in and Account, so an order URL also survives reload. It does not change the production entry, proxy or server routing. The fixture banner and session controls stay outside the product layout. Other feature content remains a shell placeholder. No real session, API request, charge or partner exchange occurs.

- Register `TripsListRoute` in `PortalPages.trips` and `TripsOrderRoute` in `PortalPages.order`. Each accepts the shell's `href`/`navigate`, a stable `BookingService` and a non-secret per-login `sessionKey`. The fixture's [portal.tsx](portal.tsx) demonstrates stable page components receiving the binding through context. Phong supplies the real context and authenticated GET; keep the service stable for that login and enforce ownership on the server.
- Opening a list row navigates to `/trips/<CP bookingId>`. Vinh's checkout and Khôi's inbox can use the same destination for a known CP order; never substitute a provider booking ID, payment ID or PMS reference. The order route performs only the owned detail read, so unrelated list/recovery failures do not prevent viewing that order. It adds no recovery endpoint or payment action.
- Close details and Back to Trips use the shared router. Browser Back/Forward and reload reopen the current order. The shell retains an allowed protected URL, query and fragment through sign-in. Machine 3 still needs the production deep-link smoke under #117.
- An in-place identity or service replacement removes order content and requires returning to Trips before selecting an order again. A 401 clears the details and focuses My Trips. Invalid links perform no order read; a missing or foreign order uses the same safe message. These browser checks do not establish server authorization.
- Simulate provider confirmation, then refresh the same order. Its reservation becomes confirmed while payment stays captured. This is one simulated outcome, not #96's durable capture/dispatch or #93's actual Commerce projection.

## Review checklist

- Desktop and narrow mobile (360px and 1280px): group buttons, native booking table, stacked mobile state labels, persistent top bar and collapsible sidebar. Check zoom/reflow, visible focus, keyboard access to Load more, focus on the persistent Order details heading when refreshing or retrying, and focus after closing order details. Check that an unauthorized or missing-order response clears the old booking. Refresh and Retry move focus to a persistent heading before the previous result disappears. Load more retains focus on its button during loading. When it finishes, if focus is still there, move to the first newly added booking's View order status button; if there are no new bookings and the control disappears, focus the group heading. Do not steal focus if the user has moved elsewhere. Verify the last page, unavailable-page retry, duplicate-only terminal page and visible-label/accessible-name match. A session refusal moves focus to My Trips.
- Switch groups or replace the service while a page request is pending; old rows, cursors and callbacks must not affect the new source. Keep the authenticated route keyed by session identity even when a transport instance is reused. Supply a non-secret per-login `sessionKey` to `TripsPage`, never an access or refresh token. Changes to this key or the service instance remount the Trips subtree, clearing old selections, results and pending reads. Reopen a new authenticated deep link through the route rather than retaining a previous account's order ID. Repeat an opaque cursor and confirm duplicates do not produce duplicate rows. A nonterminal page with no new booking IDs is rejected rather than continuing indefinitely; a terminal duplicate-only page is accepted. Retry after an unavailable result without changing the original group/cursor. The reviewed Tokyo checkout-boundary fixture has five active bookings; verify the three pages contain 2, 2 and 1 rows and end without a repeated cursor.
- Open a CP order with no provider booking ID, refresh a simulated confirmation, and observe that capture and confirmation remain independent. Inspect rejected/refund-pending and cancelled/refund-failed rows. No second-charge action is shown.
- Empty, unavailable and unauthorized fixtures must differ. A not-owned/missing order must not disclose whether another customer's order exists.
- Pending and Active takes precedence for paid ongoing stays, including reviewed or unreviewed stays on their checkout date. The checkout date is inclusive in the property's authoritative local time zone. After that date, confirmed unreviewed stays move to Not Reviewed and reviewed stays to Past. Verify immediately before and at the next local midnight (Tokyo/Seoul: 15:00 UTC on the checkout date). The fixture simulates Commerce with explicit property zones and a fixed clock; it never uses the customer's browser clock. A date passing alone cannot make a pending reservation confirmed, cancelled or reviewable.

## Integration remaining

- SCAFFOLD [Phong / mpe1903] implement authenticated shared HTTP GET and production session binding. Inject `createBookingService(authenticatedGet)` into the shared-shell Trips route components above; the isolated `TripsPage` remains available. Keep the injected service stable for the session and change the non-secret session key when the login changes. Handle 401 centrally and never trust IDs as authorization. The authenticated transport must use bounded, cancellable same-origin HTTPS reads, reject unexpected redirects before following them, avoid storing customer responses in browser or shared caches, and must not automatically issue a payment action. Commerce/gateway must enforce ownership on each read and return private no-store responses. The adapter checks cancellation before sending, after receiving and after parsing; it accepts only 200 application/json responses, known booking groups, nonempty opaque continuation cursors and exact UUID/currency syntax. These are defensive browser checks, not authorization. The feature treats unexpected gateway 403 on a group read as access denied; on a known-order read it uses the same unavailable-order message as 404.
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

### Local verification on 10 December 2026

- Node 24: formatting, lint, type checking, production build and 75 tests passed. Line coverage was 95.98%; changed executable lines against `17deeb8b` were 95.56%. No coverage thresholds or dependency versions changed. The component callback tests use deterministic hook/ref scheduling and do not emulate the DOM.
- Playwright with headless Microsoft Edge exercised the real components on the local Vite server using synthetic, controllable service promises. Verified focus during paging, intermediate and terminal pages, duplicate-only terminal pages, moving elsewhere before a reply, order refresh and close, account-switch cancellation, late-response suppression and session refusal. These are browser/component checks, not authenticated Commerce or PP integration.
- Desktop 1280px, mobile 360px and reflow at 320px retained the viewport width with a 350-character unbroken property name. Property text wraps within Trips, including order details; it is not truncated or interpreted as HTML.
- Before independent approval, record a fresh hosted CI run for the exact pushed head, rerun the keyboard checklist on the integrated route and complete the outstanding shared transport, paging, recovery and deployment evidence. Agent-run checks do not replace the owner's verification or independent peer review.

References: [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99), [#28](https://github.com/ISYS3462-Squad10HN/customer/issues/28), [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116), [M2 C4 views](../../../../docs/design/M2-C4-Views.md), [web checklist](../../../../docs/M2-Web-Standard.md), [pinned OpenAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml), [pinned AsyncAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-provider.asyncapi.yaml). CP-SRS v1.2 CP-BOOK-S02 and CP-MONEY-U02; Common Requirements v1.1 FE-M02/M03 and FE-U01/U02. PMS Proposed 0.1 remains provisional; no partner contract changes are made.

### Security acceptance before live integration

- Use synthetic accounts A and B. Open A's order, hold a paging/detail response, sign out or switch to B, and release the late response. No A booking, order selection, cursor or error should appear or issue a follow-up read under B. Sign back in and verify fresh reads. Test a 401 from any Trips read and a 403/404 on a foreign booking.
- Verify same-origin transport, no unexpected redirect following, bounded timeouts, no customer data in persistent browser storage or service-worker caches, no tokens or payment references in URLs/logs, and server-side ownership of the requested IDs. The adapter cannot establish these controls by itself.
- Use hostile synthetic provider/room text and malformed JSON/UUID/currency values. Render text safely; keep technical error bodies, PMS relay IDs and raw room IDs out of the customer view. CP order and provider booking IDs remain available in the owned detail for support. Unknown extension fields are discarded.
- Preserve the existing PP/PMS ownership and unknown-outcome rules. Do not strip partner ID prefixes or loosen the pinned browser schema without agreement in API Contract #11. Keep the recent view fixture-only and leave cancellation/review writes to #86 and #88/#100.
- Record actual browser and authenticated integration results separately from unit tests; do not claim security compliance or full acceptance on mocked evidence.
