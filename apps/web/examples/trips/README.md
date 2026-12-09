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

- Desktop and narrow mobile (360px and 1280px): group buttons, native booking table, stacked mobile state labels, persistent top bar and collapsible sidebar. Check zoom/reflow, visible focus, keyboard access to Load more, and focus after closing order details.
- Switch groups while a page request is pending; stale results must not appear in another group. Repeat an opaque cursor and confirm duplicates do not produce duplicate rows. Retry after an unavailable result without changing the original group/cursor.
- Open a CP order with no provider booking ID, refresh a simulated confirmation, and observe that capture and confirmation remain independent. Inspect rejected/refund-pending and cancelled/refund-failed rows. No second-charge action is shown.
- Empty, unavailable and unauthorized fixtures must differ. A not-owned/missing order must not disclose whether another customer's order exists.
- The fixture places an ongoing unreviewed stay in Pending and Active solely to demonstrate a possible overlap rule. Actual group/date precedence belongs to the backend and must be agreed and tested with Commerce; fixture assignments are not a decision or proof of eligibility.

## Integration remaining

- SCAFFOLD [Phong / mpe1903] implement authenticated shared HTTP GET and signed-in route. Inject `createBookingService(authenticatedGet)` into `TripsPage`; mount with a key that changes on session identity changes and keep the injected service stable for that session. Handle 401 centrally and never trust IDs as authorization.
- SCAFFOLD [Khôi / khoile4058565] implement shared `usePagedResults` (#116). Replace the temporary Trips-specific coordinator with the shared hook; preserve the `BookingPageRequest` loader and the independent Trips rendering. Do not create a second shared paging abstraction.
- SCAFFOLD [Vinh / Vinhle1710] and [Nam / ncpz] confirm mutually exclusive grouping, final-date boundary, fresh-session discovery of unresolved/cancelled/rejected orders, and payment detail recovery. The optional `recent` adapter is intentionally not mapped to an invented HTTP endpoint. `GET /bookings/{bookingId}` already reads the CP order even when PP identity is absent. The current browser Booking DTO does not establish an authoritative property time zone or current review eligibility.
- SCAFFOLD [Hùng / s4045608] connect authoritative review eligibility under #88/#100 and cancellation/refund actions under #86. An available date or an absent review ID alone cannot authorize review creation. A 202 cancellation response is only submission acknowledgement. Notification-triggered refresh and payment detail retrieval need the agreed interfaces; the present code reads the status in the booking DTO.

## Verification

Run `npm run lint`, `npm run typecheck`, `npm test`, `npm run build` and `npm run coverage` with Node 24. Record the exact tested commit, browser widths and keyboard results. The unit tests are fixture/static-render tests, not evidence of live Commerce or PP. Client hook integration and browser tests are still required; do not mark #99 Done until the linked acceptance and deployment evidence is complete.

References: [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99), [#28](https://github.com/ISYS3462-Squad10HN/customer/issues/28), [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116), [M2 C4 views](../../../../docs/design/M2-C4-Views.md), [web checklist](../../../../docs/M2-Web-Standard.md), [pinned OpenAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml), [pinned AsyncAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-provider.asyncapi.yaml). CP-SRS v1.2 CP-BOOK-S02 and CP-MONEY-U02; Common Requirements v1.1 FE-M02/M03 and FE-U01/U02. PMS Proposed 0.1 remains provisional; no partner contract changes are made.
