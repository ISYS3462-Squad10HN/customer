# Customer Portal wireframes

Team 19 M1 review for [issue #9](https://github.com/ISYS3462-Group10HN/customer/issues/9). The local layouts use Tokyo and Seoul. The cross-squad fixture uses Hanoi. The [frontend C4 views](C4-Views.md) describe the reusable behaviour behind the screens.

## Search and room selection

```text
Desktop
+------------------------------------------------------------------+
| RoomScanner                  Search / Trips / Events / Profile    |
| Japan  [Tokyo]   Check-in / Check-out   Guests / Rooms   [Search]  |
|------------------------------------------------------------------|
| Keyword & filters     | Tokyo results                            |
| Room type             | [Hotel card]   [Homestay card]            |
| Wi-Fi / Bathroom      | From price     From price                 |
| AC / Accessible       | [View rooms]   [View rooms]              |
|                       | [Load more]                              |
+------------------------------------------------------------------+

Mobile
+---------------------------+
| RoomScanner         Menu  |
| Japan / Tokyo    [Edit]   |
| Dates · Guests · Rooms    |
| [Filters] [Keyword]       |
| Tokyo results             |
| [Hotel card]              |
| [View rooms]              |
| [Load more]               |
+---------------------------+
```

Selecting a provider opens its room list. Show the room name, photos, classification, availability for the selected dates, nightly price and applicable Premium discount. The room detail carries the selection into checkout. On mobile, filters open in a dialog that restores focus to the Filters button when closed. The search retains applied filters in the URL and offers a keyboard-accessible Load more action alongside viewport-triggered paging.

### Cross-squad city search

For the M1 walkthrough, use the proposed single-source design from [story #40](https://github.com/ISYS3462-Squad10HN/customer/issues/40) and [API contract PR #8](https://github.com/ISYS3462-Squad10HN/api-contract/pull/8). Keep one RoomScanner search, detail and checkout experience. Discovery routes by the validated city code: Japan and South Korea use local Provider Portal, while Vietnam and Thailand use PMS. Ownership stays internal. A fresh room link carries `cityCode`, the original `providerId` and `roomId`. The route resolves from the configured market even with an empty Discovery cache. A catalogue “from” price is indicative. Checkout verifies stay availability and the current quote with the owner before asking the customer to pay.

```text
Desktop
Rooms returned by search
+-------------------------------------------------------------------+
| Hanoi · 12–15 Jan · 2 guests      [Edit search] [Filters]         |
| Rooms in Hanoi                                                    |
| [Twin room]  From USD 50                          [View room]     |
+-------------------------------------------------------------------+

Successful search with no matches
+-------------------------------------------------------------------+
| Hanoi · 12–15 Jan · 2 guests      [Edit search] [Filters]         |
| No rooms found.                                                   |
| Try changing your dates or filters.                [Edit search]  |
+-------------------------------------------------------------------+

Search temporarily unavailable
+-------------------------------------------------------------------+
| Hanoi · 12–15 Jan · 2 guests      [Edit search] [Filters]         |
| Couldn’t load rooms right now. Try again.              [Retry]    |
+-------------------------------------------------------------------+

Mobile
Rooms returned by search
+-------------------------------------+
| Hanoi · 12–15 Jan · 2 guests        |
| [Edit] [Filters]                    |
| Rooms in Hanoi                      |
| Twin room · From USD 50             |
| [View room]                         |
+-------------------------------------+

Successful search with no matches
+-------------------------------------+
| Hanoi · 12–15 Jan · 2 guests        |
| [Edit] [Filters]                    |
| No rooms found.                     |
| Try changing your dates or filters. |
| [Edit search]                       |
+-------------------------------------+

Search temporarily unavailable
+-------------------------------------+
| Hanoi · 12–15 Jan · 2 guests        |
| [Edit] [Filters]                    |
| Couldn’t load rooms right now.      |
| Try again.                          |
| [Retry]                             |
+-------------------------------------+
```

A completed search with zero matches returns HTTP 200 and shows **No rooms found**. A required-source timeout or outage returns HTTP 503 (`SEARCH_UNAVAILABLE`) and shows the generic **Retry** state. Retry preserves the city, dates and filters and requests the same source. An old reply cannot replace a newer search. The customer sees the same room cards and status messages on either route, with a single result set.

Use the [Hanoi fixture](https://github.com/ISYS3462-Squad10HN/api-contract/blob/b2c5f78eae9412f4d8f2db5bd254612afaf5f30b/API%20contracts/search-routing-acceptance.md) for rehearsal. Cross-squad sign-off and the live quote path are pending in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31). Label any contract-compatible mock. [#53](https://github.com/ISYS3462-Squad10HN/customer/issues/53) tracks the proposed interactive timeout.

## Checkout and booking status

```text
Desktop
+------------------------------------------------------------------+
| Checkout · Seoul                       | Price summary            |
| Room, stay dates and Provider          | Nights × rooms           |
| [Adults] [Children] [Rooms]             | Premium discount         |
| [Payment provider input]               | Total and currency       |
| [Pay and request booking]              | [Return to room]         |
+------------------------------------------------------------------+

Mobile
+---------------------------+
| Checkout · Seoul          |
| Selected room and dates   |
| [Adults] [Children]       |
| [Rooms]                   |
| Total and currency        |
| [Payment provider input]  |
| [Pay and request booking] |
+---------------------------+
```

Show the room quantity rule inline (at least one room and no more rooms than adults plus children). Use the provider's current quote for the selected dates, quantity and membership eligibility. If a replacement quote changes the total, pause payment and ask the customer to accept the new amount. If the room is unavailable, offer a return to room selection.

### Changed checkout total

```text
Desktop
+----------------------------------------------------------------------+
| Price updated                        Previous total: KRW 180,000     |
| Your Premium discount expired.      New total:      KRW 200,000      |
| [Return to room]             [Accept new total and continue]         |
+----------------------------------------------------------------------+

Mobile
+--------------------------------------+
| Price updated                        |
| Your Premium discount expired.       |
| Previous total: KRW 180,000          |
| New total: KRW 200,000               |
| [Accept new total and continue]      |
| [Return to room]                     |
+--------------------------------------+
```

Accepting the new total returns the customer to checkout with the revised price. The separate **Pay and request booking** action starts payment. Recheck the quote before charging. The pre-payment quote exchange is tracked in [CP contract issue #1](https://github.com/ISYS3462-Group10HN/customer/issues/1) and [AsyncAPI proposal #6](https://github.com/ISYS3462-Group10HN/api-contract/pull/6).

### Trips and order recovery

Keep the three booking groups **Pending and Active**, **Not Reviewed** and **Past**. Show unresolved orders and cancelled or rejected outcomes in **Recent order updates**, with a link to their latest details. This gives a returning customer a way to find an order even if PP never assigned a booking ID. On desktop, show booking and payment states side by side. On mobile, stack them with explicit labels. The browser contract currently looks up bookings by booking ID. Recovering an unresolved order before a booking ID exists requires a customer-owned order lookup in the browser contract. Track that interface alongside the status flow in [#1](https://github.com/ISYS3462-Group10HN/customer/issues/1) and [#28](https://github.com/ISYS3462-Group10HN/customer/issues/28).

Show **Request cancellation** only for eligible bookings. While PP decides, show **Cancellation requested** and retain the current reservation status unless PP confirms a change.

```text
Desktop
+----------------------------------------------------------------------+
| Trips                          [Pending and Active] [Not Reviewed]   |
| [Past]                                                               |
| Recent order updates                                                 |
| Seoul stay · 20–22 Dec                [View order status]            |
| Booking: Rejected by provider        Payment: Refund pending         |
+----------------------------------------------------------------------+

Mobile
+--------------------------------------+
| Trips                                |
| [Pending and Active] [Not Reviewed]  |
| [Past]                               |
| Recent order updates                 |
| Seoul stay · 20–22 Dec               |
| Booking: Rejected by provider        |
| Payment: Refund pending              |
| [View order status]                  |
+--------------------------------------+
```

| Event | Customer-visible behaviour |
|---|---|
| Capture is still unverified | Show **Checking payment status**. Keep duplicate submission disabled and let the customer return to the same order. Send the booking request only after verified capture. |
| Capture succeeded and the booking response is uncertain | Show **Payment received** and **Checking booking status**. Recover the original order by CP order ID and display its latest known outcome. |
| PP reserved inventory and is awaiting the receptionist | Show **Awaiting provider approval** with payment received. Keep this status until an authoritative decision arrives. |
| PP publishes confirmation | Show **Booking confirmed** and send the confirmation email once. This transition does not charge the customer again. |
| Payment failed | Show the payment provider's specific customer-facing failure reason. A new payment attempt is available once the previous outcome is definitively known to be uncaptured. |
| PP rejects or cancels a captured order | Show the booking outcome separately from **Refund pending**, **Refund completed** or **Refund failed**, as reported for the original charge. Leave provider recovery in the settlement workflow. |

Keep status changes available as text and announce asynchronous changes to assistive technology. On a changed quote, move focus to the price-change heading so the customer can review the updated total before choosing an action.

## Other screens and states

| Screen | Main flow | Loading, empty, validation and error states |
|---|---|---|
| Account and profile | Choose email/phone login or Google sign-in. Registration prompts for the required fields, and profile supports residence changes and avatar updates. | Inline field errors, activation required, temporary login outage, session refresh, save/migration progress and avatar failure. |
| Search and room detail | Search by city, keyword, room type and amenities. Choose available room and dates. | Initial skeleton, empty results, stale page discarded after filter change, temporarily unavailable search with retry, room no longer available at checkout. |
| Checkout and trips | Confirm traveller counts, price and payment before requesting the room. View approval, cancellation and refund outcome. | Invalid room count, quote changed, payment declined, payment or booking status check, provider rejection, refund pending or failed. |
| Reviews | Open an eligible stay, enter independent Overall and category scores, choose matching feedback options, then submit, edit or archive. | Too early or cancelled stay, invalid score or comment length, no reviews yet, archive confirmation and retry. |
| Premium, events and inbox | Show Premium purchase and expiry. Eligible users favourite an event and open suggestions or the city search link. Admin can maintain regional events. | Payment failure, locked event, empty favourites, expired membership, no suggestions, stream reconnect and inbox fallback, event date validation. |

Search and Trips share headless pagination. Booking and Premium checkout share pending/error action behaviour. Dialog focus and selectable options are reusable common behaviours. Screens own layout and labels, hooks coordinate workflow, and service modules handle the HTTP exchange.

## Acceptance walkthrough

Use both desktop and mobile for these Milestone 1 design walkthroughs. The same cases guide Milestone 2 browser and integration tests.

| Scenario | Expected result on desktop and mobile | Requirement and test tracker |
|---|---|---|
| Filter by city, room type and amenities, then page while changing a filter | Initial load has a loading state. Both layouts show classifications and open the correct room details. Changing filters discards old replies. **Load more** remains keyboard operable and cannot duplicate cards. Completed searches with zero matches show an empty state. Closing mobile filters restores focus. | CP-SEARCH-S01–S03, M02–M03, FE-U01–U02 · [#22](https://github.com/ISYS3462-Group10HN/customer/issues/22) |
| Search Hanoi, open a bookmarked room in a fresh session, then try empty and timeout responses | Render one RoomScanner result set and resolve the bookmarked room from the city and original IDs. Show a completed empty `200` as **No rooms found**. Show `503 SEARCH_UNAVAILABLE` as a generic retry with the original criteria. Recheck live availability and the price with the owner before charging. | Customer Portal SRS §1, BE-U09 · [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31), [#40](https://github.com/ISYS3462-Squad10HN/customer/issues/40), [#53](https://github.com/ISYS3462-Squad10HN/customer/issues/53) |
| Enter invalid room quantity, then let Premium expire after a valid quote | Inline validation explains the quantity rule. The replacement quote shows previous and revised amounts, currency and the removed discount. Declining prevents payment. Accepting updates checkout before the customer pays. | CP-BOOK-S02, CP-MONEY-M01, PP-DISCOUNT-S01–S02 · [#27](https://github.com/ISYS3462-Group10HN/customer/issues/27) |
| Lose a payment response or booking reply and reopen Trips | While capture is uncertain, no booking is sent. After verified capture, an unknown booking result shows a status check. A known pending reservation shows **Awaiting provider approval**. A definitive payment decline shows the cause and sends no booking. Returning to Trips resumes status for the same order without a duplicate charge or reservation. | CP-MONEY-M01, U01–U02 · [#27](https://github.com/ISYS3462-Group10HN/customer/issues/27), [#28](https://github.com/ISYS3462-Group10HN/customer/issues/28) |
| Request cancellation for an eligible booking | Show **Cancellation requested** while the current reservation status remains visible. If PP declines, show the reason and preserve the reservation. If PP accepts, show cancellation and the actual refund status separately. | CP-MONEY-M02–M03, U02–U03 · [#28](https://github.com/ISYS3462-Group10HN/customer/issues/28) |
| Approve one captured order, then reject another before assigning a booking ID | The approved order shows confirmation with one email and no second charge. The rejected order stays accessible in Trips by CP order ID. Show booking rejection and the actual refund outcome separately, including a failed or pending refund. A provider recovery problem does not overwrite a completed customer refund. | CP-MONEY-S01, U02–U03 and selected U04 bonus, PP-MONEY-U01 bonus · [#28](https://github.com/ISYS3462-Group10HN/customer/issues/28) |

The [interview walkthrough](Interview-Walkthrough.md) connects these screens to the design report, ownership and data model. Record the reviewed revision, peer feedback and integrated design checks on [issue #9](https://github.com/ISYS3462-Group10HN/customer/issues/9). Runtime verification belongs to the linked implementation stories.
