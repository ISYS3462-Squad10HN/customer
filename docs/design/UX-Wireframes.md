# Customer Portal wireframes

Team 19 M1 review for [issue #9](https://github.com/ISYS3462-Group10HN/customer/issues/9). These layouts use Tokyo and Seoul as demo locations. The [frontend C4 views](C4-Views.md) describe the reusable behaviour behind the screens.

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

Show the room quantity rule inline. On booking submission, disable repeat clicks and show a pending state while CP reconciles the provider response. Trips has Pending and Active, Not Reviewed and Past views. Open a booking to show reservation and payment/return states separately, with the cancellation action only where applicable. Keep the latest outcome available to returning users.

## Other screens and states

| Screen | Main flow | Loading, empty, validation and error states |
|---|---|---|
| Account and profile | Choose email/phone login or Google sign-in. Registration prompts for the required fields, and profile supports residence changes and avatar updates. | Inline field errors, activation required, temporary login outage, session refresh, save/migration progress and avatar failure. |
| Search and room detail | Search by city, keyword, room type and amenities. Choose available room and dates. | Initial skeleton, empty results, stale page discarded after filter change, partner unavailable with retry, room no longer available at checkout. |
| Checkout and trips | Confirm traveller counts, price and payment before requesting the room. View approval, cancellation and return outcome. | Invalid room count, quote changed, payment declined, resolving a timeout, provider rejection, return pending or failed. |
| Reviews | Open an eligible stay, enter independent Overall and category scores, choose matching feedback options, then submit, edit or archive. | Too early or cancelled stay, invalid score or comment length, no reviews yet, archive confirmation and retry. |
| Premium, events and inbox | Show Premium purchase and expiry. Eligible users favourite an event and open suggestions or the city search link. Admin can maintain regional events. | Payment failure, locked event, empty favourites, expired membership, no suggestions, stream reconnect and inbox fallback, event date validation. |

Search and Trips share headless pagination. Booking and Premium checkout share pending/error action behaviour. Dialog focus and selectable options are reusable common behaviours. Screens own layout and labels, hooks coordinate workflow, and service modules handle the HTTP exchange.
