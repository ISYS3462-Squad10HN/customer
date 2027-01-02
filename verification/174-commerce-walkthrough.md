# Commerce walkthrough and UX review

Base: `b8aded59` (main). Scope: Customer Portal discovery, room selection, checkout, Trips and related account surfaces. The live walkthrough used the supplied test account; no payment or reservation was submitted. No credentials or customer identifiers are included here.

## Coverage

| Surface | Live observation | Remaining coverage |
|---|---|---|
| Home and `/search` | Destination selection, blank validation, party controls, date selection, search, filter application and retry. Tokyo returned a rate limit, then an empty result for the selected party. Seoul and Hanoi returned providers. | Other markets, maximum party and long stays are covered by local fixtures only where tested. |
| `/providers/:provider/rooms` and room detail | Opened Seoul rooms and a double room, inspected the location, selected dates and saw availability. The room had no photo. | Other branches and unavailable inventory were not exhaustively verified against the deployed service. |
| `/checkout` | Walked Stay → Guests → Payment, canceled the guest editor, went back to Stay and continued again. Quote displayed a KRW total, expiry and an unselected consent control; Pay stayed disabled. | No payment, failed card, redirect or real partner confirmation was submitted. Local fixtures cover recovery and quote failures. |
| `/trips` | Switched Pending and active, Not reviewed and Past. All were empty for this account; recent recovery was reported as unavailable. | Order detail, cancellation, review and payment recovery require an existing suitable order or synthetic fixtures. |
| `/account/premium`, `/account/reviews`, `/account/profile`, `/inbox` | Membership showed Standard and offered a status check. Reviews and Profile showed a generic unavailable message. Inbox showed no updates. | Premium purchase was not submitted. Private reviews are feature gated; the cause of the profile error needs service evidence. |

## Findings and changes

1. Changing a ranked search to a market without full text could retain an incompatible mode and silently prevent the update. Clear that mode when switching markets while retaining the stay and compatible filters. Destination options now expose position and total to assistive technology. Related [#104](https://github.com/ISYS3462-Squad10HN/customer/issues/104).
2. A missing room photo occupied a large empty panel and pushed the booking action down. The fallback is now a compact label and the booking panel follows it. Corrected the location punctuation in the room summary.
3. A lost demo confirmation or failed original-order read could leave checkout without a clear recovery action. Offer a read-only order status retry and wait for connectivity before checking. Explain how to refresh an expired quote. A lost response must not lead to another confirmation without checking the original order.
4. Trip cards did not show a usable order reference; shortened references can collide. Display the reference and expand it on collisions. Reject a confirmed order with an unresolved or failed payment on both list and detail reads. Improve the pending payment guidance when recent-order recovery is not connected.
5. The live rate limit disabled Retry without showing a countdown; after waiting, a single retry produced an empty result. The upstream limit needs operational investigation. Profile and review unavailability also need separate service or feature-flag verification. These observations are not proof of a client defect.

## Design references

[Booking.com](https://www.booking.com/) exposes dates, party size and cancellation prominently. [Agoda’s help center](https://www.agoda.com/info/contact.html) connects cancellation policy and booking management to the confirmed reservation. For RoomScanner, keep the selected stay and total visible, describe the actual terms before payment when the contract provides them, and link uncertain payments back to the original order. Do not invent cancellation terms or fee breakdowns absent from the quote.

## Endpoint map

The map below follows the web adapters and service controllers at the base revision. Live observations were made through the UI; they do not establish individual HTTP response contracts. Paths are relative to `/api` at the gateway.

| Operations | Evidence |
|---|---|
| `GET /providers/search`, `GET /providers/:provider/rooms`, `GET /providers/:provider/rooms/:room` | Live search, room list and detail; local fixtures for criteria changes and failure states. |
| `POST /booking-quotes` | Live quote displayed after the guest step; local quote and expiry cases. |
| `POST /bookings`, `GET /bookings/recovery`, `GET /bookings`, `GET /bookings/:booking` | Live list groups were empty. Booking submission and original-order recovery were covered by local fixtures only. |
| `GET /payments/config`, `GET /payments/:payment`, `POST /payments/:payment/card`, `GET /payments/:payment/next-action`, `POST /payments/:payment/verify` | Live card form rendered; no card submission or payment verification. Local fixtures cover recovery. |
| `POST /bookings/:booking/cancellation-requests` | Local cancellation cases only; no live cancellation requested. |
| `GET /memberships/me`, `POST /memberships/premium/checkout` | Live membership status checked; purchase not submitted. |
| `GET /demo/recover`, `POST /demo/payments/:payment/confirm`, `POST /demo/payments/:payment/decline`, `POST /demo/bookings/:booking/outcome` | Demo controls and lost replies covered in local fixtures where applicable; not exercised live. |

Partner demo operations under `/demo/partner`, and the Stripe webhook at `/webhooks/payments/stripe`, are service integrations outside this customer browser walkthrough. Their acceptance requires the owning service and partner environments.

## Verification boundaries

Local Chromium fixture checks covered desktop and narrow layouts, keyboard navigation, date dialogs and recovery. Discovery: 290 tests; Commerce: 310 tests; Trips and Commerce: 425 tests in the respective worktrees. These are overlapping suites, not a deployed integration result. The integrated web checks and exact revision are recorded in the PR. Real payment, provider approval, cancellation, screen reader and signed partner acceptance remain open. Related [#174](https://github.com/ISYS3462-Squad10HN/customer/issues/174) remains open.
