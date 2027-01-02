# Provider stand-in: tester guide

The standalone provider answers over Kafka with invented hotels. Testers choose a case by what they search, open or book. The [setup guide](../README.md) explains how to turn it on. It runs on Testing only, and Production never contains it.

Searches and rooms cover every Japanese and Korean city in the
[market snapshot](../../../apps/web/src/features/discovery/fixtures/markets.tsv).
The 29 priced markets retain their sample rates. Other known cities receive
deterministic synthetic rates and rooms without an address. Unknown codes return
`ERR_INVALID_LOCATION`. An `EXACT` search needs every criterion to match. A search without `matchMode` gets the older matching, where one matching criterion is enough. `FULL_TEXT_V1` is not supported.

## Search and rooms

For a search, type the phrase as the hotel name. For rooms, open the hotel.

| Case | Search phrase | Hotel, Tokyo / Seoul | Expected result |
| --- | --- | --- | --- |
| No answer | `test no answer` | Mori Retreat / Sori Retreat | Unavailable |
| Slow, 3 seconds | `test slow answer` | None | The city's hotels, after a retry |
| Too late, 10 seconds | `test late answer` | Aoi Residence / Bom Residence | Unavailable, and the late reply is ignored |
| Sent twice | `test repeated answer` | Kumo House / Dalsoop House | Normal, with nothing shown twice |

A dated room list and a price quote carry the same Premium offer. Bunk rooms have none.

## Bookings

These cases need `FIXTURE_BOOKINGS=true` and Commerce's own Provider Portal link. The hotel name follows the city's name.

### Quote currency cutover

The signed Testing deployment rolls out a **reader-only bridge first**. Its
ordinary apply and rollback overlays pin `FIXTURE_PP_USD_QUOTE_CUTOVER=false`
(regardless of ambient values). With no marker, it continues the old JP-USD /
KR-KRW policy and **writes no marker**; deploying this PR alone cannot make a
pre-bridge fallback unreadable. A bridge that sees a marker always honors it,
even with initialization turned off.

After an independently approved cutover, both JP and KR quote **USD cents**: nightly USD rate × nights × rooms, less
the applicable discount. A customer's refund uses the amount and currency of
their capture, not a new quote or an exchange rate. Provider-internal prices,
shared PMS owner-collected payments and real partner topics are not changed.

The stand-in rebuilds bookings from retained **request** records, which have no
quoted amount. Only an explicitly enabled writer snapshots the end (next)
offset of each quote partition. It writes this boundary once to its existing
private compacted recovery topic, under a reserved non-order key, and waits for
acknowledgement **and broker read-back** before answering. A local timeout waits
on the same send; a recreated consumer retains the original candidate offsets.
A differing durable marker blocks recovery rather than replacing the boundary.
No new topic, ACL or partner message is needed.
The first request below the recorded offset keeps the old policy (including
Korean won). At or above it, a new order uses USD. Retries of an existing order
keep the original quote. Restarts read the same boundary, not today's offsets.
A malformed, conflicting or out-of-range marker stops booking replay; a retained
capture inconsistent with a reconstructed version also stops instead of issuing
a spurious refund.

No initializer is exposed in the ordinary signed path. Use the writer only in an
isolated rehearsal here. A separate Vinh-owned protected operation under #497/#229
must first verify **both the running and rollback image digests** are approved
bridge readers, including a paid-booking replay, not just process/catalogue
health. Retain the signed baseline; do not opt in merely by changing an .env
value. If the compatible rollback target or its evidence is missing, hold
the cutover and keep the reader-only baseline.

For that separately approved rollout, pause new fixture checkout, drain pending
requests and verify the previous responder and any in-flight producer have
stopped before starting another process on the same broker. Keep ingress
paused until the boundary is acknowledged and read back, including across a
process restart after an uncertain delivery. Preserve the seven-day request retention;
complete history and the compacted log are prerequisites for replay. Never
delete the recovery log, recreate the quote topic, run overlapping
responders or reuse offsets from another environment. A pre-USD image does not
understand the private marker and will refuse booking recovery. Do not roll it
back over USD history. Keep bookings disabled or restore a compatible signed
image and matched history with the operator's approval. No historical order,
capture or refund is migrated by this change.

| Hotel in Japan | Hotel in South Korea | What happens |
| --- | --- | --- |
| Nami Hostel | Nabi Hostel | The hotel declines after about 15 seconds. The payment is refunded. |
| Tsubaki Villa | Haebit Villa | The hotel confirms after about 15 seconds and cancels 30 seconds later. The payment is refunded. |
| Hikari Suites | Haneul Suites | The hotel never decides. The booking waits until the customer cancels. |
| Kiri Guesthouse | Nuri Guesthouse | The price arrives after 10 seconds, too late, so no booking can start. |
| Sora Inn | Boram Inn | The replies to the booking and to a cancellation get lost. Commerce recovers from the status and the outcome. |
| Kumo House | Dalsoop House | Every message arrives twice. The booking and the payment must still happen once. |
| Any other | Any other | The hotel confirms after about 15 seconds. |

The length of the stay adds a delivery problem at any of these hotels:

| Nights | What happens |
| --- | --- |
| 3 | The hotel's decisions arrive newest first. At Tsubaki Villa or Haebit Villa the cancellation comes before the confirmation, so the payment is refunded and never released. |
| 4 | Booking and cancellation replies take 25 seconds and status replies take 5. The hotel's confirmation arrives before them, and the booking must still happen once. |

Mori Retreat, Sori Retreat, Aoi Residence and Bom Residence cannot be booked, because their room lists never arrive in time. Kumo House and Dalsoop House have no free rooms on weekend stays.

A customer can cancel while the booking waits or after it is confirmed.

After a restart the provider reads the request topics again and reaches the same prices, booking IDs and decisions. It then sends every decision again, and Commerce ignores the ones it already has. This has limits:

- A reply that was still waiting to be sent is lost with the restart. Commerce asks for the status again with the original booking and key.
- It forgets a booking when its messages expire after about seven days. A paid cancellation is kept longer, in its own topic.
- Changing a sample price or a hotel's behaviour also changes how older bookings are read. Settle open bookings on Testing first.
- Bookings do not reduce the number of free rooms.

## Event suggestions

With `FIXTURE_EVENTS=true` the provider suggests the two best rated sample hotels with free rooms for a saved event in any known Japanese or Korean city. The ratings are invented. Put a phrase anywhere in the event's name:

| Phrase in the event name | What happens |
| --- | --- |
| `test no rooms` | `NO_AVAILABLE_PROVIDERS` |
| `test unknown location` | `INVALID_LOCATION` |
| `test no answer` | No reply. Event asks four times, one minute apart. |
| `test slow answer` | The reply comes after 3 seconds. |
| `test late answer` | Each reply comes after 70 seconds, when Event has already asked again. |
| `test repeated answer` | The reply comes twice. |

## Payout account setup

With `FIXTURE_PAYOUTS=true`, open `/partner-fixture/payouts` on the Testing site and act as the owner of one invented hotel in Australia. The page follows [merged API contract #52](https://github.com/ISYS3462-Squad10HN/api-contract/commit/75c5bfdb28e735b63c9fe4f31101a60fb3b096dc) at `75c5bfdb`: a provider uses its permanent public UUID, has one payout account and one legal main country, even with hotels in several countries. It needs Commerce's own payout account setup. Never enter real personal or bank details.

| Action | What happens |
| --- | --- |
| Open the page | It shows the account's status now. |
| Set up payouts, or Continue setup | The browser goes straight to the payment provider's setup page. |
| Finish or leave setup | The browser comes back, and the page asks for the status again. |
| Use an expired setup link | The browser gets a new link. |
| Test cases: Send a late request | The request is 90 seconds old. Commerce refuses it and creates no link. |
| Test cases: Send the request twice | Both requests are the same. Only the first answer is used. |

When Commerce does not answer within 10 seconds, the page says so and shows no old status. The page asks once more after 5 seconds with the same request. It never logs or keeps a setup link. It ignores an answer with an expired link, a missing or invalid time, or any field that is not in the contract.

## Partner cities through the PMS

The same container also carries a synthetic PMS with its own login, `pms-fixture`. With `DISCOVERY_CATALOGUE_PMS=true` it answers the city, hotel and room requests of [PMS Part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479c/technical-documents/pms-contract/01-search-operations.md) for the Testing cities. The Testing market list includes 12 regions from the proposed
[geography model](https://github.com/RMIT-Squad-9-System-Architecture/pps-provider-portal-master/blob/main/design-rationales/geography-design-rationales/03-administrative-division-model.md).
For Squad 4 it includes 116 French and 77 German synthetic city entries.
The [PMS questionnaire](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/main/technical-documents/external-systems/phase-1-squad-4-joins-pms/answers/03-squad-4-answers.md)
gives counts and examples including Paris (PAR) and Lyon (LYS), and does not publish the full list.
Except for Paris and Lyon, the French and German city selection and codes are synthetic.
Names are drawn from [GeoNames](https://www.geonames.org/export/) (CC BY).
Replace them with the partner's published city list when available.
These entries and their hotels are for Testing only.

Search Hanoi, then type a phrase as the hotel name or open a hotel:

| Case | Search phrase | Hotel | Expected result |
| --- | --- | --- | --- |
| Normal | `Lake` | Hanoi Lake Hotel | Hotels and rooms, with listed prices and a missing-photo message |
| No match | `no such hotel` | None | An empty result, not an error |
| No answer | `test no answer` | Hanoi Sen Retreat | Unavailable |
| Slow, 1 second | `test slow answer` | None | The city's hotels |
| Too late, 10 seconds | `test late answer` | Hanoi Tre Residence | Unavailable, and the late reply is ignored |
| Sent twice | `test repeated answer` | Hanoi May House | Normal, with nothing shown twice |
| PMS outage | `test unavailable` | Hanoi Offline Inn | Unavailable |
| Hotel withdrawn after the search | None | Hanoi Withdrawn Inn | Not found |
| Room withdrawn after the list | None | Hanoi Changing Inn, Twin Room | Not found |

At startup the Testing picker needs a representative search, read-only room
list and room detail in Japan, South Korea, Vietnam, Thailand, France and
Germany. The provider and room IDs must agree across those reads. If any
fixture source has search but no usable room path, the expanded fixture
choices stay hidden. This is a startup check, not a promise that every room
will remain available. Record the signed Testing images and matching
configuration, the paired search-to-detail journeys across the fixture
sources, recovery/rollback and the operator's acceptance under
[#497](https://github.com/ISYS3462-Squad10HN/customer/issues/497) and
[#229](https://github.com/ISYS3462-Squad10HN/customer/issues/229) separately.


## PMS search modes

The Testing stand-in accepts `ALL` and `ANY` on `pms.search.providers.request` and answers on the corresponding response topic. It compares the [adopted PMS contract pin](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479c/technical-documents/pms-contract/01-search-operations.md) with the [proposed PMS search revision](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/3c3193747ae2bc6b6dc3630d1ebee04fa51266a3/technical-documents/pms-contract/01-search-operations.md). The comparison does not establish a shared schema or partner agreement.

`ALL` applies every filter to the same room and orders providers by name. `ANY` scores matching terms and filter values, including the proposed bed, Wi-Fi and hostel synonyms, then orders by score, the fixture's equal ratings and name. Room summaries include matching listings. A provider-name or category match includes all its listings.

An `ANY` cursor refers to the initial ordered snapshot for ten minutes and is bound to its city, filters and page size. A missing, expired or mismatched snapshot returns `INVALID_CURSOR`. The stand-in limits concurrent snapshots and returns a retryable `SEARCH_UNAVAILABLE` when full. Snapshots are in memory and disappear on restart. The current Customer Portal sends `ALL` to PMS. This fixture also accepts the contract's `ANY` requests for Testing probes.

## Partner bookings through the PMS

With `FIXTURE_PMS_BOOKINGS=true` the synthetic PMS also gives prices, books, cancels and sends the outcomes of [PMS Parts 2 and 4](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/0ebe479c/technical-documents/pms-contract). It needs Commerce's own PMS link.

The partner page books one fixed hotel room, so testers choose the case by the number of rooms and nights. Everything else, such as 4 rooms or 1 room for 1 night, is normal: the hotel confirms after about 15 seconds, and a cancellation refunds the payment about 15 seconds later.

**1 room: the price**

| Nights | What happens |
|---|---|
| 2 | Every message of this order arrives twice. It must still be booked and refunded once. |
| 3 | The price arrives after 15 seconds, when Commerce has asked again. |
| 4 | No price arrives. Commerce gives up after about a minute. |
| 5 | The hotel is busy twice, then gives its price. |
| 6 | The hotel stays busy. Commerce gives up after about 20 seconds. |
| 7, 8, 9, 10, 11, 12 | The price is refused: `ROOM_NOT_FOUND`, `INVALID_DATE_RANGE`, `INVALID_QUANTITY`, `NOT_ENOUGH_ROOMS`, `INVALID_REQUEST`, `QUOTE_MISMATCH`. |
| 13 | A new price for an earlier order fails, because its payment page is still open. The first price is normal. |
| 14 | A new price for an earlier order is refused, because that order was paid. The first price is normal. |

**2 rooms: the result of the booking**

| Nights | What happens |
|---|---|
| 1 | The reply gets lost. The outcome tells the result after about 10 seconds. |
| 2 | The result is unknown, then booked. |
| 3 | The result is unknown, then the payment is refunded and nothing is booked. |
| 4 | The reply gets lost, then the hotel says that it was too late (`DEADLINE_EXPIRED`) and refunds. |
| 5 | The result stays unknown until the customer cancels. |
| 6 | The reply takes 25 seconds and arrives after the hotel's confirmation. |
| 7, 9, 10, 11, 13, 15, 16 | The booking is refused and the payment refunded: `ROOM_NOT_FOUND`, `QUOTE_EXPIRED`, `QUOTE_MISMATCH`, `QUOTE_SUPERSEDED`, `QUANTITY_EXCEEDS_GUESTS`, `PAYMENT_AMOUNT_MISMATCH`, `NOT_ENOUGH_ROOMS`. |
| 8, 12, 14 | The booking is refused without a refund: `QUOTE_NOT_FOUND`, `INVALID_REQUEST`, `PAYMENT_NOT_COMPLETED`. |

**3 rooms: after the booking.** Cancel the stay for 5 nights and more.

| Nights | What happens |
|---|---|
| 1 | The hotel never decides. |
| 2 | The hotel declines after about 15 seconds and refunds. |
| 3 | The hotel confirms, cancels 30 seconds later and refunds. |
| 4 | The same, but the outcomes arrive together with the newest first. |
| 5 | The refund fails. |
| 6 | The refund fails, then the hotel returns the money another way. |
| 7 | The refund succeeds, then the bank sends it back. |
| 8 | The stay is cancelled without a refund. |
| 9, 10, 11, 12 | The cancellation is refused: past check-in, wrong status, `BOOKING_ENDED`, `INVALID_REQUEST`. |
| 13 | The reply to the cancellation gets lost. The outcome arrives after about 10 seconds. |
| 14, 15 | The result of the cancellation is unknown, then cancelled (14) or refused (15). |

No payment page exists. PayPal does not know the test order, so go back to the site yourself. A booking request at or before the price's expiry counts as paid. A later one counts as not paid (`PAYMENT_NOT_COMPLETED`, no refund). Only the case of 2 rooms for 9 nights simulates money taken after expiry (`QUOTE_EXPIRED`, full refund).

The PMS has the same limits after a restart as the [bookings](#bookings) above, but it does not keep a cancellation longer than its messages.

## Expanded Testing discovery

The main validation web build enables `VITE_TESTING_MARKETS` alongside the
Testing Discovery image. Normal release builds leave it disabled. The local
picker preview can be opened with `VITE_TESTING_MARKETS=true` in the web
development environment. The picker first probes the matching PP and PMS
search routes. If any probe fails it hides the expanded markets until a reload
succeeds. The probe does not prove room detail, booking or live partner acceptance.

To activate the complete Kafka flow on Testing, provision the existing
fixture principals and ACLs, then set `DISCOVERY_CATALOGUE_PMS=true`,
`FIXTURE_BOOKINGS=true`, `FIXTURE_PMS_BOOKINGS=true` and
`FIXTURE_EVENTS=true` in the protected Testing environment. Enable the
corresponding Commerce PP/PMS and Event Kafka links. See the
[Testing setup](../README.md) for credential and deployment requirements.
Payout setup remains separately gated because it creates sandbox accounts.
