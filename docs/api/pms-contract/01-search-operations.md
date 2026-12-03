---
tags: [api-contract, pms, kafka, search, milestone-1]
aliases: [PMS Contract Search, PMS search operations, Listing Search contract]
status: proposed
created: 2026-11-28
---
# PMS contract, part 1: search operations (draft 0.2)

> [!abstract] Summary
> The search part of the PMS contract between Squad 9 and Squad 10: the Kafka messages that a Customer Portal sends to the PMS module Listing Search to list the other squad's cities, search its providers and read their details, room listings and room details, and the answers it gets. The messages reuse the search types of Squad 9's API contract 1.0.0 (PP-API-01 to PP-API-05), so each Customer Portal can keep its request and response types, and every result names the squad that owns it. Listing Search answers from the PMS copy, which holds no availability, so a search carries no dates: `availableQuantity` is the listed number of rooms, prices are base prices, and a requester may cache answers without the stay (Team 18 K70). Team 18 wrote this part (T65). Every point is **Proposed by Squad 9** until Squad 10 confirms it.

**Điều hướng:** ⬆ [[technical-documents/pms-contract/00-index|PMS Contract]] · [[design-rationales/01-pms-plan|PMS Plan]] · [[AGENTS|Project Rules]]

## 1. Scope and sources

| Item | Value |
|---|---|
| Part | Search, answered by the PMS module Listing Search |
| Written by | Squad 9, Team 18 (Customer Portal), board task T65. Team 18 builds Listing Search (PM3, Team 18 K61) |
| Requesters | The Customer Portal of each squad. In Squad 9 this is Search Service |
| Responder | The PMS, module Listing Search, on Machine 5 |
| Level | Ultimo, Kafka only (BE-U09). There is no REST version |
| Status | Proposed by Squad 9 on 2026-11-28. Squad 10 reviewed it on 2026-11-29 (`ncpz`, `Vinhle1710` on PR #5), and this revision answers that review in sections 3, 4.3, 7 and 10. The same evening Group 20 of Squad 10 (`Quang6574`) agreed to open points 1, 2, 4 and 5 of section 12 as an initial answer, and `subscriptionValidTo` became a date after its answer (sections 3 and 10). Draft 0.1 was merged on 2026-11-30. Draft 0.2 records Group 19's answer of 30 November (`ncpz` on PR #5): it confirmed open point 3 and the `ALL` rule of open point 6, asked that the rating fields stay provisional (section 3, open point 7), and asked for an example in the other direction (section 9). Draft 0.2 also requires `https://` image and logo URLs (section 3, open point 8), which Group 20 accepted for image previews (`Quang6574` on PR #7); logos are still open. Not yet agreed: `ncpz` wrote that Group 20 and Squad 10's broker owner "still need to verify the publication/city catalogue and actual broker settings", and that Group 19 does not sign off those details or the whole PMS contract |
| Other parts | Booking (T66, Team 18), ratings, and the Provider Portal part with Listing Publication. They use the envelope and the rules of section 3 |

| Source | Text |
|---|---|
| BE-U09 | "Communicate with other ecosystems through the Property Management System using a message broker such as Kafka." |
| Both SRSs, section 1 | "every room published for cross-platform sharing becomes visible and bookable on both platforms" |
| Lecturer, Project Discussion, 23 November 2026, 16:51 | "the Customer Portal needs to get the rooms provided by the other Squad from your PMS." "This will be another API contract that you develop with the other squad. Each of you keep a copy of your PMS contract in your repository." |
| PMS plan, sections 3 and 5 | The PMS keeps a copy of shared listings with static data only (PM6). Topics are `pms.<domain>.<action>.request` and `.response`, and every message reuses the envelope of the squad contracts and adds `squadCode` (PM4) |
| Team 18 K64 | The search topics copy the squad contract: `pms.search.providers.*` and `pms.search.rooms.*`, not one `pms.listing.search` topic |
| Team 18 K70 | Searches of the other squad's rooms carry no dates. The answer gives the listed quantity and the base price, and Squad 9 caches it by `listingHash` |

## 2. Operations

| ID | Operation | Topics | Mirrors, in Squad 9's contract 1.0.0 | Requirements |
|---|---|---|---|---|
| PMS-API-01 | Cities of the other squad | `pms.search.cities.request` and `.response` | PP-API-01 | CP-SEARCH-S01 |
| PMS-API-02 | Provider search | `pms.search.providers.request` and `.response` | PP-API-02 | CP-SEARCH-S01, CP-SEARCH-S02, CP-SEARCH-M01, CP-SEARCH-M02 |
| PMS-API-03 | Provider details | `pms.search.providers.request` with `providerId`, and `.response` | PP-API-03 | CP-SEARCH-S03 |
| PMS-API-04 | Room listings of a provider | `pms.search.rooms.request` and `.response` | PP-API-04 | CP-SEARCH-S03 |
| PMS-API-05 | Room details | `pms.search.rooms.request` with `roomId`, and `.response` | PP-API-05 | CP-SEARCH-S03 |

The booking part continues the numbering from PMS-API-06.

## 3. Rules for every search operation

**Who asks whom.** A Customer Portal sends its request to its own squad's broker, and the PMS answers on the same broker. Listing Search answers from the PMS copy and asks no Provider Portal, so a search message never reaches the other squad's broker.

**The requesting squad's own rooms are left out.** The envelope's `squadCode` names the squad that asks. The PMS answers only with listings of the other squad, because a Customer Portal gets its own squad's rooms from its own Provider Portal. A request from Squad 9 returns Squad 10's rooms, and a request from Squad 10 returns Squad 9's rooms.

**Searches carry no dates (Team 18 K70).** The PMS copy has the base price and the total number of rooms of each listing, but no availability (PM6, PMS plan section 3). Therefore:
- A requester sends no `checkIn`, `checkOut` or `rooms`, even when the customer has chosen a stay. If they are sent, the PMS ignores them.
- In every answer, `availableQuantity` is the listed number of rooms: the total number of rooms of the listing, or the sum over the matching listings. Squad 9's contract already defines this case for a search without dates: "the listed quantity when no dates are given" (PP-API-04).
- Every price is the base price per night in USD, before any discount. `hasPremiumDiscount` is always false and `premiumDiscount` is always null, because the PMS never receives Premium discounts (PMS plan section 3) and a customer's Premium belongs to the squad where they signed up.
- The real check is the quote. The booking part sends it through the PMS to the Provider Portal that owns the room, which checks the rooms left for the chosen nights before the customer pays (PM6).
- A requester must not show these values as availability for a stay. Squad 9's Customer Portal shows "Availability is checked when you book" next to the other squad's results.

Example: a Squad 9 customer searches Tokyo for 24 to 27 December 2026 and sees "Sakura Hotel: 10 Double rooms, from 120 USD a night". The request carried only `cityCode` and the filters. If 9 of the 10 rooms are booked for those nights, the quote for 2 rooms fails with `NOT_ENOUGH_ROOMS`, and the customer has paid nothing.

**Caching (Team 18 K70).** An answer does not depend on the stay, so customers who search the same criteria for different stays can share one cached answer. Squad 9's Search Service keys a provider page by `listingHash` and the page's `cursor`, and a room page by `providerId`, `listingHash` and `cursor`: `search:pms:providers:{listingHash}:{cursor}` and `search:pms:rooms:{providerId}:{listingHash}:{cursor}` in Team 18's T25, section 2, where `cursor` is `first` for the first page. `listingHash` is the SHA-256 of the normalised criteria without `checkIn`, `checkOut` and `rooms` (`cityCode`, `q` trimmed and in lower case, sorted `roomTypes`, `providerCategories` and `amenities`, `matchMode`, `limit`). It keeps pages, provider details and room details for 60 seconds, and the city list for 24 hours. A room that its provider withdraws, or whose subscription ends, therefore leaves Squad 9's pages within 60 seconds: the PMS stops answering it at once (next paragraph), and a page cached just before may still show it until the page expires. Quotes and bookings are never cached, so in that time the room can be seen but not quoted or paid for. Squad 10 chooses its own cache, within the same rule: an answer may be shared across stays.

**Subscription end (PM10).** A listing is shared only while its provider's PMS subscription is active. `subscriptionValidTo` (section 10) is the last day of the subscription, a date read in the time zone of the listing's branch (`branch.city.timeZone`), as Squad 9's contract reads every date (conventions, section 4: "ISO-8601 local date `YYYY-MM-DD`, in the time zone of the branch or event city"). The subscription covers that whole day and ends at 00:00 on the next day in that time zone. Listing Search compares this end with the time it reads each request, and leaves out a listing whose subscription has ended, even when the PMS job that withdraws such listings every minute has not run yet. PMS-API-02 then no longer returns the provider, and PMS-API-03 to PMS-API-05 answer `PROVIDER_NOT_FOUND` or `ROOM_NOT_FOUND`, as for a withdrawn listing. Booking Relay checks the quote and the booking the same way (part 2, PMS-API-06 and PMS-API-07), so nobody can quote or pay for the room once the subscription has ended.

Example from Squad 10's review: Sakura Hotel in Tokyo has `subscriptionValidTo` `2026-12-20`. Its subscription ends at 00:00 on 21 December in Tokyo, which is 15:00:00 UTC on 20 December. Squad 9's Search Service cached the Tokyo results page at 14:59:40 UTC and the page of the Standard Double Room at 14:59:50 UTC.

| Time (UTC, 20 December) | The customer | What happens |
|---|---|---|
| 15:00:01 | Searches Tokyo with the same criteria | The cached page still lists Sakura Hotel until 15:00:40. A search with other criteria reaches the PMS, which leaves Sakura Hotel out |
| 15:00:01 | Opens the link of the room | The cached page shows the room until 15:00:50. Without a cached page, PMS-API-05 answers `ROOM_NOT_FOUND` |
| 15:00:01 | Asks for a quote | Booking Relay answers `ROOM_NOT_FOUND` (part 2). The customer cannot pay |

A requester tells a room that is no longer shared apart from a PMS that cannot answer. `PROVIDER_NOT_FOUND` and `ROOM_NOT_FOUND` are not retryable, and Squad 9 shows that the room is no longer available. `SEARCH_UNAVAILABLE` is retryable, and Squad 9 offers to search again.

**Squad and country of each result.** Every provider, room and city in an answer carries `squadCode`, the squad that owns it. This is the only field added to Squad 9's types. The country is already in the types: `branches[].city.countryCode` for a provider, `branch.city.countryCode` for a room. The booking part identifies a room of the other squad by its `roomId` together with this `squadCode`. The IDs are those that the owning Provider Portal gave, never IDs made by the PMS, so the same `providerId` and `roomId` lead from a search result to the room details and to the quote of part 2, as Sakura Hotel's do in the examples of both parts. A link to a room of the other squad therefore needs only `squadCode`, `cityCode`, `providerId` and `roomId`: with them a requester calls PMS-API-05 without an earlier search.

**Ratings.** `rating` is the latest summary that the PMS module Rating Sharing holds for the provider (PM8). Its values come from the Customer Portal of the provider's squad, and `asOf` is when that portal calculated them. If Rating Sharing holds no summary yet, `overallAverage` is null, `reviewCount` is 0 and `asOf` is the time of the answer.

**The rating fields are provisional** until the Ratings part is reviewed (open point 7). With the rule above, a provider whose summary has not reached Rating Sharing looks the same as a provider whose Customer Portal counted zero reviews. Group 19 asked on 30 November to keep the two apart: "CP needs to distinguish 'no summary received' from a verified zero, so we don't show a false zero rating count." The Ratings part decides how an answer shows that no summary has arrived, and this paragraph changes with it.

**Public data only (BE-M05).** Answers are built from the public listing data of section 10. No answer contains a provider's login email or phone, PayPal account or other private account data. No request contains customer data, because a guest may search without signing in.

**Image and logo URLs.** Every URL in `imageUrls` and `logoUrl` is an absolute `https://` URL. A Customer Portal puts these URLs straight into its own pages, which are served over HTTPS, so the customer's browser loads each image from the owning squad's storage. The image does not pass through the PMS or through either squad's backend, and Squad 9 draws this on its frontend container diagram as "Loads room images [HTTPS]" from Search Components to Squad 10's Provider Portal ([Team 18 PR #164](https://github.com/RMIT-Squad-9-System-Architecture/cps-customer-portal-master/pull/164), merged on 30 November 2026 as 4b728d0). Browsers block or rewrite an `http://` image on an HTTPS page, so such a URL would show as a broken image. The storage therefore answers any browser without a sign-in, and does not refuse an image because the page that shows it belongs to the other squad (open point 8).

**Pagination.** As section 5 of Squad 9's contract: `limit` from 1 to 50, default 20, and an opaque `cursor`. The PMS uses keyset pagination, so the next page never reads earlier rows again. A cursor never encodes dates.

## 4. Messages and topics

### 4.1 Envelope

Every message uses the envelope of section 8.2 of Squad 9's contract with these values:

| Field | Type | Rule |
|---|---|---|
| `messageId` | string (UUID) | New for every message, including resends |
| `correlationId` | string (UUID) | Request: the request ID, the same on every resend. Response: copied from the request |
| `type` | string | Payload type: `CityListRequest`, `CityListResponse`, `ProviderSearchRequest`, `ProviderSearchResponse`, `RoomListingsRequest` or `RoomListingsResponse`. The names are those of Squad 9's contract, so Squad 9 reuses its types (K64) |
| `version` | integer | 1 |
| `source` | string, `CP` or `PMS` | `CP` from a Customer Portal, `PMS` from the PMS |
| `squadCode` | string | **Added for the PMS (PM4).** Pattern `^SQUAD-[0-9]+$`, for example `SQUAD-9`. In a request: the squad that asks. In a response: copied from the request |
| `replyTo` | string, requests only | The matching `.response` topic |
| `attempt` | integer, requests only | 1 on the first send, increased by 1 on each resend |
| `sentAt` | timestamp | ISO-8601 in UTC |
| `status` | string, responses only | `OK` or `ERROR` |
| `error` | object, only when `status` is `ERROR` | `code`, `message`, `retryable` and optional `details`, as in section 6 of Squad 9's contract. The `correlationId` stands for its `requestId`. An `OK` response has no `error` field, as in rule 8.2 |
| `payload` | object or null | Defined with each operation; null on an error response |

### 4.2 Topics

Each topic exists on the broker of each squad (PMS plan section 5). The creator follows rule 8.4 of Squad 9's contract: the consumer creates the topic and sets its partitions. The PMS therefore creates the request topics, and each Customer Portal creates the response topics on its own broker. Every topic has 3 partitions.

| Topic | Producer | Consumer | Created by | Key | Payload | Operations |
|---|---|---|---|---|---|---|
| `pms.search.cities.request` | Customer Portal of each squad; in Squad 9, Search Service | PMS, Listing Search | PMS | `squadCode` of the envelope | `CityListRequest` | PMS-API-01 |
| `pms.search.cities.response` | PMS, Listing Search | The Customer Portal that asked | That Customer Portal | `squadCode` of the envelope | `CityListResponse` | PMS-API-01 |
| `pms.search.providers.request` | Customer Portal of each squad | PMS, Listing Search | PMS | `cityCode` | `ProviderSearchRequest` | PMS-API-02, PMS-API-03 |
| `pms.search.providers.response` | PMS, Listing Search | The Customer Portal that asked | That Customer Portal | `cityCode` | `ProviderSearchResponse` | PMS-API-02, PMS-API-03 |
| `pms.search.rooms.request` | Customer Portal of each squad | PMS, Listing Search | PMS | `providerId` | `RoomListingsRequest` | PMS-API-04, PMS-API-05 |
| `pms.search.rooms.response` | PMS, Listing Search | The Customer Portal that asked | That Customer Portal | `providerId` | `RoomListingsResponse` | PMS-API-04, PMS-API-05 |

**Access.** On each broker the PMS connects with its own SASL/SCRAM user over TLS, from Machine 5's address only, with ACLs on `pms.*` topics only (PMS plan section 5, Team 18 K62). For this part it may create and read the three request topics and write the three response topics. Squad 9's Search Service may write the three request topics and create and read the three response topics.

### 4.3 Timing and resends

- A requester follows rule 8.3 of Squad 9's contract, as the PMS plan does for every PMS request (PM5): it waits 10 seconds for an answer, resends after 2, 4 and 8 seconds with a new `messageId`, the same `correlationId` and `attempt` increased by 1, and gives up after the fourth attempt. It also resends on an `ERROR` whose `retryable` is true.
- Rule 8.3 sets the longest a requester waits, not the shortest. A Customer Portal may stop earlier, for example to give an interactive search a shorter deadline, and then answers its own frontend with its own error. The PMS needs nothing for this: a search changes nothing, and a requester that has stopped waiting logs and drops a late answer as an unknown `correlationId` (rule 8.3). Squad 9's Search Service keeps all four attempts, because each search reads one source chosen by its city, so it has nothing else to show while it waits, and Listing Search normally answers the first attempt within 1 second.
- Listing Search answers from the PMS database and waits for no Provider Portal, so it aims to answer within 1 second. The 3-second wait for a Provider Portal in PM5 applies to the booking part only.
- A search changes nothing, so the PMS may answer a resend by searching again instead of storing its first answer. This is a deliberate exception to rule 8.3, under which the responder "sends the stored response again": the stored response is there so that "handling by `correlationId` stops an effect from happening twice", and a search has no effect.
- A search has no dead-letter topic: after the fourth attempt nothing is left to reconcile, and the customer can search again. Squad 9's Search Service then answers its frontend with `503 SEARCH_UNAVAILABLE`.
- An `OK` answer with empty `items` means that Listing Search ran the search and found no match. A requester never turns a timeout, a late answer or an error into an empty list, so the customer can tell "no room matches" from "search again". Squad 9 answers `503 SEARCH_UNAVAILABLE` in those cases, as in the previous bullet.

### 4.4 Quota of the PMS user (BE-U04)

On each broker the PMS user gets a `producer_byte_rate`, as every user of the squad contracts does. Squad 9 sets 5,242,880 bytes (5 MiB) per second on its broker, the same total as Squad 9's Provider Portal users. Search answers are the largest PMS flow towards a Customer Portal, and they use the same types as the Provider Portal's search answers: 50 searches per second with 50 providers of about 1 KB each is about 2.5 MB per second (Squad 9's contract, `03-quality-attributes.md` section 4). The other PMS messages on Squad 9's broker, such as rating requests and forwarded bookings, are small. When the quota is reached, the broker rejects nothing: it slows the PMS producer, and the answers arrive later. Squad 10 sets the quota of the PMS user on its own broker.

## 5. Shared types

These types are copied from Squad 9's contract (`01-shared-types.md`) so that Squad 10 needs no other document. Formats follow section 4 of that contract: identifiers are UUID strings, timestamps are ISO-8601 in UTC, enumerations are UPPER_SNAKE_CASE and field names are camelCase.

| Type | Values |
|---|---|
| `RoomType` | `BUNK_BED`, `SINGLE_TWIN_BED`, `DOUBLE_BED` |
| `ProviderCategory` | `RESORT`, `HOTEL`, `MOTEL_HOSTEL`, `HOMESTAY` |
| `Amenity` | `FREE_WIFI`, `PRIVATE_BATHROOM`, `AIR_CONDITIONING`, `DISABLED_FACILITIES`, `KITCHEN`, `WASHING_MACHINE`, `PETS_ALLOWED` |

`Money`

| Field | Type | Rule |
|---|---|---|
| `currency` | string | ISO-4217. Every price in the PMS is in `USD` (PMS plan section 3) |
| `value` | string | Decimal with two places |

`CityRef`

| Field | Type | Rule |
|---|---|---|
| `cityCode` | string | Pattern `^[A-Z]{2}-[A-Z]{3}$` in both squads (PM12) |
| `name` | string | Display name |
| `countryCode` | string | ISO-3166-1 alpha-2 |
| `timeZone` | string | IANA time zone |

`BranchRef`

| Field | Type | Rule |
|---|---|---|
| `branchId` | string (UUID) | |
| `name` | string | Property name shown to customers |
| `address` | string | Street address |
| `city` | CityRef | |

`RatingSummary`, provisional until the Ratings part is reviewed (section 3, open point 7)

| Field | Type | Rule |
|---|---|---|
| `overallAverage` | number or null | One decimal; null when there is no review |
| `reviewCount` | integer | Number of active reviews |
| `asOf` | timestamp | When the provider's Customer Portal calculated the values (section 3) |

`DiscountPolicy` is not needed: `premiumDiscount` is always null in a PMS answer.

## 6. PMS-API-01 Cities of the other squad

The customer picks a city before searching (CP-SEARCH-S01), so a Customer Portal needs the other squad's city codes. Squad 9's contract serves its own cities by REST only (PP-API-01), so the PMS adds this operation on Kafka.

**Request** `CityListRequest`: the payload is an empty object. The envelope's `squadCode` is the squad that asks.

**Response** `CityListResponse`

| Field | Type | Rule |
|---|---|---|
| `items` | PmsCityRef[] | Every city that has at least one shared listing of another squad, sorted by `countryCode`, then `name` |
| `items[].cityCode` | string | Pattern `^[A-Z]{2}-[A-Z]{3}$` |
| `items[].name` | string | Display name |
| `items[].countryCode` | string | ISO-3166-1 alpha-2 |
| `items[].timeZone` | string | IANA time zone |
| `items[].squadCode` | string | **Added.** The squad whose rooms are in this city |

`PmsCityRef` is `CityRef` with `squadCode`. The PMS builds the list from the city object that every shared listing carries (PM12). A city with no shared room is not listed, so a customer is never offered a city with no results. Squad 9 caches the list for 24 hours, so a city whose first room has just been shared may take up to a day to appear in Squad 9's search form.

Example (request from Squad 9; Squad 10's city codes are examples until Squad 10 lists them)

```json
{
  "messageId": "2c7e9a41-5f3b-4d8e-9a6c-1b0f7d3e5a92",
  "correlationId": "8d1f4b6a-3e9c-4a7f-b2d5-6c0e9a1f4b83",
  "type": "CityListRequest",
  "version": 1,
  "source": "CP",
  "squadCode": "SQUAD-9",
  "replyTo": "pms.search.cities.response",
  "attempt": 1,
  "sentAt": "2026-11-28T10:00:00Z",
  "payload": {}
}
```

```json
{
  "messageId": "6a3d8f2c-1b7e-4c9a-8e5f-0d4b2a7c9e16",
  "correlationId": "8d1f4b6a-3e9c-4a7f-b2d5-6c0e9a1f4b83",
  "type": "CityListResponse",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-11-28T10:00:00Z",
  "status": "OK",
  "payload": {
    "items": [
      { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo", "squadCode": "SQUAD-10" },
      { "cityCode": "KR-SEL", "name": "Seoul", "countryCode": "KR", "timeZone": "Asia/Seoul", "squadCode": "SQUAD-10" }
    ]
  }
}
```

Errors: `SEARCH_UNAVAILABLE` (section 11).

## 7. PMS-API-02 Provider search

**Request** `ProviderSearchRequest` on `pms.search.providers.request`, the fields of PP-API-02 without the stay:

| Field | Type | Required | Rule |
|---|---|---|---|
| `cityCode` | string | yes | A city from PMS-API-01 |
| `q` | string | no | 1 to 100 characters, trimmed; case-insensitive |
| `roomTypes` | RoomType[] | no | A listing qualifies with any of the values |
| `providerCategories` | ProviderCategory[] | no | The provider has any of the values |
| `amenities` | Amenity[] | no | A listing qualifies only with every value |
| `matchMode` | `ALL` or `ANY` | no | Default `ALL` |
| `limit` | integer | no | 1 to 50, default 20 |
| `cursor` | string | no | Opaque, from the previous page |
| `checkIn`, `checkOut`, `rooms` | | not sent | Ignored by the PMS (section 3) |

**Matching**, as PP-API-02 with the copy instead of live rooms:
- A result is a provider of another squad with at least one shared listing in a branch in `cityCode`. A listing is shared from its publication until it is withdrawn or its provider's PMS subscription ends (PM10, section 3).
- `ALL` (CP-SEARCH-S01 to CP-SEARCH-S03): a provider matches when `q` is a case-insensitive substring of its name (`sa` matches "Sakura Hotel"), its category is one of `providerCategories`, and at least one of its shared listings in `cityCode` qualifies. A listing qualifies when its `roomType` is one of `roomTypes` and it has every value of `amenities`. A filter that is not sent restricts nothing. Type and amenities are checked on the same listing, so two listings never add up to a match, and the result fields `branches`, `roomTypes`, `amenities`, `availableQuantity` and `lowestPricePerNight` cover the qualifying listings only. Squad 9 proposes the same rule for PP-API-02 in its contract 1.0.0, so that a customer gets the same matches in the cities of both squads.
- `ANY` (CP-SEARCH-M01): `q` is tokenised and searched with full-text search over provider name, provider category, room names, room types and amenities. Terms and filter values are combined with OR. Results are ordered by the number of matched terms and filters, then by `rating.overallAverage`, then by name. The synonyms of PP-API-02 apply: "single bed" and "twin bed" mean `SINGLE_TWIN_BED`, "double bed" means `DOUBLE_BED`, "bunk bed" means `BUNK_BED`, "wifi" means `FREE_WIFI`, and "hostel" and "motel" mean `MOTEL_HOSTEL`.
- Lazy loading (CP-SEARCH-M02): keyset pagination, as section 3.

Example of `ALL` in Tokyo with `roomTypes` `SINGLE_TWIN_BED` and `DOUBLE_BED`, and `amenities` `FREE_WIFI` and `KITCHEN`:

| Shared listings of a provider in Tokyo | Matches | Why |
|---|---|---|
| A Double room with `FREE_WIFI` only | No | No listing has `KITCHEN` |
| A Double room with `FREE_WIFI` and `KITCHEN` | Yes | One listing has an asked type and both amenities |
| A Double room with `FREE_WIFI`, and a Twin room with `KITCHEN` | No | Neither listing has both amenities, and two listings never add up |

In the same way, `roomTypes` `DOUBLE_BED` with `amenities` `FREE_WIFI` does not match a provider whose Double room has no `FREE_WIFI` and whose Twin room has it. Sakura Hotel matches that search through its Standard Double Room (section 9).

**Response** `ProviderSearchResponse`

| Field | Type | Rule |
|---|---|---|
| `items` | PmsProviderSummary[] | |
| `nextCursor` | string or null | Null on the last page |

`PmsProviderSummary` is `ProviderSummary` of PP-API-02 with `squadCode`:

| Field | Type | Rule in a PMS answer |
|---|---|---|
| `providerId` | string (UUID) | The ID given by the owning Provider Portal |
| `name` | string | Provider name |
| `category` | ProviderCategory | |
| `logoUrl` | string (URL) or null | Public `https://` URL in the owning squad's storage (section 3). It does not expire |
| `branches` | BranchRef[] | Branches in `cityCode` that have matching listings |
| `roomTypes` | RoomType[] | Room types of the matching listings |
| `amenities` | Amenity[] | Amenities of the matching listings |
| `availableQuantity` | integer | Sum of the listed number of rooms of the matching listings (section 3) |
| `lowestPricePerNight` | Money | Lowest base price of the matching listings |
| `hasPremiumDiscount` | boolean | Always false (section 3) |
| `rating` | RatingSummary | From Rating Sharing (section 3) |
| `matchScore` | integer | Number of matched terms and filters; 0 in `ALL` mode |
| `squadCode` | string | **Added.** The squad that owns the provider |

Example: a Squad 9 customer searches Double rooms in Tokyo for 24 to 27 December. Search Service sends no dates.

```json
{
  "messageId": "4e9a1c7b-2d5f-4b8e-a3c6-7f0d9e2b5a14",
  "correlationId": "b1f6d3a8-9c2e-4f7a-8b5d-1e4c7a0f3d62",
  "type": "ProviderSearchRequest",
  "version": 1,
  "source": "CP",
  "squadCode": "SQUAD-9",
  "replyTo": "pms.search.providers.response",
  "attempt": 1,
  "sentAt": "2026-11-28T10:15:00Z",
  "payload": {
    "cityCode": "JP-TYO",
    "roomTypes": ["DOUBLE_BED"],
    "matchMode": "ALL",
    "limit": 20
  }
}
```

```json
{
  "messageId": "9f2b6d4e-7a1c-4e3b-8d5a-3c6e0b9f2a71",
  "correlationId": "b1f6d3a8-9c2e-4f7a-8b5d-1e4c7a0f3d62",
  "type": "ProviderSearchResponse",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-11-28T10:15:00Z",
  "status": "OK",
  "payload": {
    "items": [
      {
        "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17",
        "name": "Sakura Hotel",
        "category": "HOTEL",
        "logoUrl": "https://pp.squad10.example/media/providers/3d8f1a6c/logo.webp",
        "branches": [
          {
            "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
            "name": "Sakura Hotel Shinjuku",
            "address": "3-12-1 Shinjuku, Shinjuku-ku",
            "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" }
          }
        ],
        "roomTypes": ["DOUBLE_BED"],
        "amenities": ["FREE_WIFI", "AIR_CONDITIONING", "PRIVATE_BATHROOM"],
        "availableQuantity": 10,
        "lowestPricePerNight": { "currency": "USD", "value": "120.00" },
        "hasPremiumDiscount": false,
        "rating": { "overallAverage": 4.5, "reviewCount": 86, "asOf": "2026-11-28T09:00:00Z" },
        "matchScore": 0,
        "squadCode": "SQUAD-10"
      }
    ],
    "nextCursor": null
  }
}
```

`availableQuantity` 10 is the number of Double rooms the hotel lists, not the number free from 24 to 27 December.

Errors: `CITY_REQUIRED`, `UNKNOWN_CITY`, `INVALID_FILTER`, `INVALID_CURSOR`, `SEARCH_UNAVAILABLE` (section 11).

## 8. PMS-API-03 Provider details

The provider page of a provider of the other squad (CP-SEARCH-S03, "Explore a provider and its rooms"). Its rooms come from PMS-API-04.

**Request** `ProviderSearchRequest` on `pms.search.providers.request` with `providerId`:

| Field | Type | Required | Rule |
|---|---|---|---|
| `providerId` | string (UUID) | yes | From a PMS-API-02 result |
| `cityCode` | string | yes | Only branches in this city. Required here, unlike PP-API-03, because it is the message key and a requester always knows the city it searched |

**Response** `ProviderSearchResponse` with one item in `items`, shaped as `PmsProviderDetails`, and `nextCursor` null. `PmsProviderDetails` has every field of `PmsProviderSummary` except `matchScore`, plus:

| Field | Type | Rule |
|---|---|---|
| `description` | string | Public description, up to 2,000 characters |
| `publicContact.website` | string (URL) or null | Public contact chosen by the provider, never the login email or phone |
| `publicContact.phone` | string (E.164) or null | Front-desk phone, separate from the login phone |
| `branches[].roomCount` | integer | Number of shared listings in the branch |

In details, `availableQuantity`, `lowestPricePerNight`, `roomTypes` and `amenities` cover every shared listing of the provider in `cityCode`.

Example payloads (the envelope is as in section 7)

```json
{
  "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17",
  "cityCode": "JP-TYO"
}
```

```json
{
  "items": [
    {
      "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17",
      "name": "Sakura Hotel",
      "category": "HOTEL",
      "logoUrl": "https://pp.squad10.example/media/providers/3d8f1a6c/logo.webp",
      "branches": [
        {
          "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
          "name": "Sakura Hotel Shinjuku",
          "address": "3-12-1 Shinjuku, Shinjuku-ku",
          "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" },
          "roomCount": 2
        }
      ],
      "roomTypes": ["DOUBLE_BED", "SINGLE_TWIN_BED"],
      "amenities": ["FREE_WIFI", "AIR_CONDITIONING", "PRIVATE_BATHROOM"],
      "availableQuantity": 16,
      "lowestPricePerNight": { "currency": "USD", "value": "120.00" },
      "hasPremiumDiscount": false,
      "rating": { "overallAverage": 4.5, "reviewCount": 86, "asOf": "2026-11-28T09:00:00Z" },
      "squadCode": "SQUAD-10",
      "description": "Business hotel five minutes from Shinjuku Station, with a 24-hour front desk.",
      "publicContact": { "website": "https://sakura-hotel.example", "phone": "+81333561234" }
    }
  ],
  "nextCursor": null
}
```

Errors: `PROVIDER_NOT_FOUND`, `CITY_REQUIRED`, `UNKNOWN_CITY`, `SEARCH_UNAVAILABLE` (section 11).

## 9. PMS-API-04 and PMS-API-05 Room listings and room details

Called when the customer opens a provider of the other squad (PMS-API-04) or one of its rooms (PMS-API-05) (CP-SEARCH-S03).

**Request** `RoomListingsRequest` on `pms.search.rooms.request`:

| Field | Type | Required | Rule |
|---|---|---|---|
| `providerId` | string (UUID) | yes | The message key |
| `cityCode` | string | yes | Only branches in this city |
| `roomId` | string (UUID) | no | Asks for one room (PMS-API-05) |
| `limit` | integer | no | 1 to 50, default 20 |
| `cursor` | string | no | Opaque, from the previous page |
| `checkIn`, `checkOut`, `rooms` | | not sent | Ignored by the PMS (section 3) |

**Response** `RoomListingsResponse`

| Field | Type | Rule |
|---|---|---|
| `items` | PmsRoomListing[] | One `PmsRoomDetails` item when `roomId` was sent |
| `nextCursor` | string or null | Null on the last page, and always null when `roomId` was sent |

`PmsRoomListing` is `RoomListing` of PP-API-04 with `squadCode`:

| Field | Type | Rule in a PMS answer |
|---|---|---|
| `roomId` | string (UUID) | The ID given by the owning Provider Portal. The booking part uses it with `squadCode` |
| `branch` | BranchRef | |
| `name` | string | Room name |
| `roomType` | RoomType | |
| `amenities` | Amenity[] | |
| `maxGuests` | integer | Adults plus children one room can hold |
| `availableQuantity` | integer | The listed number of rooms of this listing (section 3) |
| `pricePerNight` | Money | Base price, before any discount |
| `premiumDiscount` | DiscountPolicy or null | Always null (section 3) |
| `imageUrls` | string (URL)[] | 1 to 10 public `https://` images in the owning squad's storage (section 3); the first is the cover. They do not expire |
| `squadCode` | string | **Added.** The squad that owns the room |

`PmsRoomDetails` (PMS-API-05) has every field of `PmsRoomListing`, plus:

| Field | Type | Rule |
|---|---|---|
| `description` | string | Up to 2,000 characters |
| `provider.providerId` | string (UUID) | |
| `provider.name` | string | |
| `provider.category` | ProviderCategory | |
| `provider.logoUrl` | string (URL) or null | Public `https://` URL in the owning squad's storage (section 3) |

Example of PMS-API-04, payloads only

```json
{
  "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17",
  "cityCode": "JP-TYO",
  "limit": 20
}
```

```json
{
  "items": [
    {
      "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
      "branch": {
        "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
        "name": "Sakura Hotel Shinjuku",
        "address": "3-12-1 Shinjuku, Shinjuku-ku",
        "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" }
      },
      "name": "Standard Double Room",
      "roomType": "DOUBLE_BED",
      "amenities": ["FREE_WIFI", "AIR_CONDITIONING", "PRIVATE_BATHROOM"],
      "maxGuests": 2,
      "availableQuantity": 10,
      "pricePerNight": { "currency": "USD", "value": "120.00" },
      "premiumDiscount": null,
      "imageUrls": [
        "https://pp.squad10.example/media/rooms/c9e4b2a7/1.webp",
        "https://pp.squad10.example/media/rooms/c9e4b2a7/2.webp"
      ],
      "squadCode": "SQUAD-10"
    },
    {
      "roomId": "5b7e0c3f-8a2d-4f6b-9c1e-4d6a8f2b0e73",
      "branch": {
        "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
        "name": "Sakura Hotel Shinjuku",
        "address": "3-12-1 Shinjuku, Shinjuku-ku",
        "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" }
      },
      "name": "Twin Room",
      "roomType": "SINGLE_TWIN_BED",
      "amenities": ["FREE_WIFI", "AIR_CONDITIONING"],
      "maxGuests": 2,
      "availableQuantity": 6,
      "pricePerNight": { "currency": "USD", "value": "135.00" },
      "premiumDiscount": null,
      "imageUrls": ["https://pp.squad10.example/media/rooms/5b7e0c3f/1.webp"],
      "squadCode": "SQUAD-10"
    }
  ],
  "nextCursor": null
}
```

Example of PMS-API-05, payloads only

```json
{
  "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17",
  "cityCode": "JP-TYO",
  "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31"
}
```

```json
{
  "items": [
    {
      "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
      "branch": {
        "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
        "name": "Sakura Hotel Shinjuku",
        "address": "3-12-1 Shinjuku, Shinjuku-ku",
        "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" }
      },
      "name": "Standard Double Room",
      "roomType": "DOUBLE_BED",
      "amenities": ["FREE_WIFI", "AIR_CONDITIONING", "PRIVATE_BATHROOM"],
      "maxGuests": 2,
      "availableQuantity": 10,
      "pricePerNight": { "currency": "USD", "value": "120.00" },
      "premiumDiscount": null,
      "imageUrls": ["https://pp.squad10.example/media/rooms/c9e4b2a7/1.webp"],
      "squadCode": "SQUAD-10",
      "description": "Double room of 18 m2 on a high floor, with a work desk and blackout curtains.",
      "provider": {
        "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17",
        "name": "Sakura Hotel",
        "category": "HOTEL",
        "logoUrl": "https://pp.squad10.example/media/providers/3d8f1a6c/logo.webp"
      }
    }
  ],
  "nextCursor": null
}
```

**Example in the other direction.** Squad 10's Customer Portal opens a link to a room of Squad 9 without an earlier search, which Group 19 asked to see on 30 November. The room is the Deluxe Double Room of Sunrise Residence in Da Nang, from the examples of PP-API-03 to PP-API-05 in Squad 9's contract, and the PMS answers from its copy.

- The envelope's `squadCode` is `SQUAD-10`, the squad that asks, in the request and in the response. The room's `squadCode` is `SQUAD-9`, the squad that owns it.
- `providerId`, `branchId` and `roomId` are the IDs that Squad 9's Provider Portal gave, the same as in Squad 9's contract. Squad 10 keeps them in its link and sends them back unchanged.
- `availableQuantity` 3 is the number of Deluxe Double rooms that the residence lists: PP-API-03 of Squad 9's contract counts 8 listed rooms, 3 Deluxe Double and 5 Twin. The PP-API-04 example also shows 3 for the stay of 24 to 27 December, because none of them is booked for those nights. The PMS answer would still show 3 if all of them were.
- The price is the base price of 45.00 USD and `premiumDiscount` is null, although Squad 9's Provider Portal gives this room a Premium policy (section 3).

```json
{
  "messageId": "8e3cd0b4-ef19-40e1-b584-df21230dc821",
  "correlationId": "ea14be20-64ed-416b-b88f-2b625612649f",
  "type": "RoomListingsRequest",
  "version": 1,
  "source": "CP",
  "squadCode": "SQUAD-10",
  "replyTo": "pms.search.rooms.response",
  "attempt": 1,
  "sentAt": "2026-11-30T03:00:00Z",
  "payload": {
    "providerId": "0b7f4c2e-5d1a-4e8b-9c3f-6a2d8e1b7f40",
    "cityCode": "VN-DAD",
    "roomId": "e6a2d9c4-1f7b-4e3a-8c5d-2b9f0a7e4c16"
  }
}
```

```json
{
  "messageId": "a516016a-36cc-4224-b69f-8c257b14c7cf",
  "correlationId": "ea14be20-64ed-416b-b88f-2b625612649f",
  "type": "RoomListingsResponse",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-10",
  "sentAt": "2026-11-30T03:00:00Z",
  "status": "OK",
  "payload": {
    "items": [
      {
        "roomId": "e6a2d9c4-1f7b-4e3a-8c5d-2b9f0a7e4c16",
        "branch": {
          "branchId": "b1d4f7a2-3c6e-4b9a-8d2f-5e1a7c3b9d06",
          "name": "Sunrise Residence Riverside",
          "address": "123 Lakeview Road",
          "city": { "cityCode": "VN-DAD", "name": "Da Nang", "countryCode": "VN", "timeZone": "Asia/Ho_Chi_Minh" }
        },
        "name": "Deluxe Double Room",
        "roomType": "DOUBLE_BED",
        "amenities": ["FREE_WIFI", "AIR_CONDITIONING", "PRIVATE_BATHROOM"],
        "maxGuests": 2,
        "availableQuantity": 3,
        "pricePerNight": { "currency": "USD", "value": "45.00" },
        "premiumDiscount": null,
        "imageUrls": ["https://pp.roomscanner.example/media/rooms/e6a2d9c4/1.webp"],
        "squadCode": "SQUAD-9",
        "description": "Double room facing the river, 28 m2, with a work desk and a rain shower.",
        "provider": {
          "providerId": "0b7f4c2e-5d1a-4e8b-9c3f-6a2d8e1b7f40",
          "name": "Sunrise Residence",
          "category": "HOTEL",
          "logoUrl": "https://pp.roomscanner.example/media/providers/0b7f4c2e/logo.webp"
        }
      }
    ],
    "nextCursor": null
  }
}
```

Errors: `PROVIDER_NOT_FOUND`, `ROOM_NOT_FOUND`, `CITY_REQUIRED`, `UNKNOWN_CITY`, `INVALID_FILTER`, `INVALID_CURSOR`, `SEARCH_UNAVAILABLE` (section 11).

## 10. Data that Listing Search needs in the PMS copy

Listing Search answers only from the copy that the module Listing Publication keeps (PM3). PM6 lists the static data of a shared listing: room ID, name, type, description, city, address, public image URLs, amenities, base price in USD, total number of rooms, `squadCode` and `listingVersion`. The answers and the rules of this part need more than that list, so the publish message of the Provider Portal part must also carry the fields marked "Not in PM6".

| Data in a search answer | In PM6 |
|---|---|
| `roomId`, room `name`, `roomType`, room `description`, `amenities`, `imageUrls` (`https://` only, section 3) | Yes |
| `pricePerNight` (base price), `availableQuantity` (total number of rooms), `squadCode` | Yes |
| `branch.address`, `branch.city` with `cityCode`, `name`, `countryCode` and `timeZone` (PM12) | Yes |
| `maxGuests` | Not in PM6 |
| `branchId` and the branch `name` | Not in PM6 |
| `providerId`, provider `name`, `category` and `logoUrl` (`https://` only, section 3) | Not in PM6 |
| Provider `description` and `publicContact` (PMS-API-03) | Not in PM6 |
| `rating` | From Rating Sharing, not from the listing (PM8) |
| `subscriptionValidTo`: the last day of the provider's PMS subscription, an ISO-8601 date such as `2026-12-20`, read in the branch's time zone. It is never in an answer; Listing Search filters on it (section 3) | Not in PM6 |

A Provider Portal sends the last day of the subscription as it stores it, so it converts nothing; Squad 10's Provider Portal stores this date (its answer of 29 November on PR #5). When the subscription is renewed, the listing is sent again with the new date (the Provider Portals part). All the other missing fields are public data that each Provider Portal already sends to its own Customer Portal in search answers (PP-API-02 to PP-API-05), so publishing them adds no private data to the PMS. `subscriptionValidTo` stays inside the PMS.

## 11. Errors

Every error is a response with `status` `ERROR`, the `error` object of section 4.1 and a null `payload`.

| Code | Retryable | When | Operations |
|---|---|---|---|
| `CITY_REQUIRED` | false | `cityCode` is missing | PMS-API-02 to PMS-API-05 |
| `UNKNOWN_CITY` | false | `cityCode` is not in the PMS-API-01 list for the requesting squad, for example one of its own cities | PMS-API-02 to PMS-API-05 |
| `INVALID_FILTER` | false | An enumeration value is unknown, `q` is longer than 100 characters, or `limit` is out of range | PMS-API-02, PMS-API-04 |
| `INVALID_CURSOR` | false | `cursor` was not issued by the PMS or was issued for different criteria | PMS-API-02, PMS-API-04 |
| `PROVIDER_NOT_FOUND` | false | `providerId` is missing from a `pms.search.rooms.request` or is not a UUID, or the provider is unknown, has no shared listing in `cityCode` (for example because its subscription has ended), or belongs to the requesting squad | PMS-API-03, PMS-API-04, PMS-API-05 |
| `ROOM_NOT_FOUND` | false | `roomId` is not a UUID, or the room is unknown, withdrawn, its provider's PMS subscription has ended (section 3), or it belongs to the requesting squad. A withdrawn room gets the same code as an unknown one | PMS-API-05 |
| `SEARCH_UNAVAILABLE` | true | The PMS cannot read its database | All |

Example of an error response

```json
{
  "messageId": "0e5c2a9d-4b8f-4d1a-9c7e-6f3b1d8a2e45",
  "correlationId": "d4a7e1c9-2f6b-4b3d-8a9e-5c1f7b0d3e28",
  "type": "ProviderSearchResponse",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-11-28T10:20:00Z",
  "status": "ERROR",
  "error": {
    "code": "UNKNOWN_CITY",
    "message": "VN-HAN is not a city of another squad.",
    "retryable": false,
    "details": { "cityCode": "VN-HAN" }
  },
  "payload": null
}
```

## 12. Open points for Squad 10

1. Squad 10 confirms or changes the topic names, keys and creators of section 4.2, the envelope values `source` `PMS` and `squadCode` `SQUAD-<number>`, and the operation IDs PMS-API-01 to PMS-API-05.
2. Squad 10's Provider Portal team, which builds Listing Publication, adds the fields of section 10 to the publish message.
3. Squad 10's Customer Portal reads `availableQuantity` and the prices as the listed quantity and the base price, never as availability for a stay (PMS plan section 10, point 5). First answer, `ncpz` on PR #5, 29 November 2026: "CP will show catalogue quantities and base prices as indicative, never as confirmed availability or the final price." **Confirmed by Group 19** (`ncpz` on PR #5, 30 November 2026): "we'll treat catalogue counts and base prices as indicative. The owning PP quote confirms availability and the final amount before CP charges."
4. Squad 10 lists its city codes in the pattern `^[A-Z]{2}-[A-Z]{3}$`. The examples above use `JP-TYO` and `KR-SEL` from PM12.
5. Squad 10 sets the quota of the PMS user on its own broker (section 4.4).
6. Squad 10 confirms the `ALL` rule of section 7 (every selected amenity on one listing) and the subscription rule of section 3. **Group 19 confirmed the `ALL` rule** (`ncpz` on PR #5, 30 November 2026): "one listing must satisfy the selected room type and all requested amenities." The subscription rule is still open.
7. The Ratings part decides how an answer shows that Rating Sharing holds no summary for a provider yet, so that a requester can tell it apart from a provider with zero reviews (Group 19, 30 November). Until then the rating fields are provisional (section 3).
8. Squad 10's Provider Portal publishes only `https://` image and logo URLs, and its storage serves them to any browser without a sign-in, including on Squad 9's pages (section 3). Squad 9 added this point on 30 November, when it drew where its frontend loads the images of Squad 10's rooms. Group 19 then asked whether Group 20 "can publish stable HTTPS URLs that the other squad's browser can load without signing in or needing a short-lived link". **Answer for Group 20** (`Quang6574` on PR #7, 30 November 2026): "ok. this apply for images previews only." Squad 9 asks Group 20 whether "images previews" includes the provider logo (`logoUrl`). Until Group 20 answers, the rule for `logoUrl` stays open.

On 29 November Group 20 answered points 1, 2, 4 and 5 with "agree", as an initial answer. On 30 November Group 19 confirmed point 3 and the `ALL` rule of point 6, and asked for point 7. Group 19 also wrote that Group 20 and Squad 10's broker owner "still need to verify the publication/city catalogue and actual broker settings", so points 1, 2, 4 and 5 stay open until they have done so. The subscription rule of point 6 and point 7 are open too. On 30 November Group 20 answered point 8 for image previews; the rule for logos stays open until it says whether logos count.

## 13. Alternatives considered

| Point | Rejected option | Why |
|---|---|---|
| Dates | The PMS asks the owning Provider Portal for availability on every search | Against PM6 and Team 18 K37, and every search would cross both squads |
| Dates | Add an `availabilityChecked` flag to each result | Changes the types shared with Squad 9's Provider Portal, while the requester already knows that a city belongs to the other squad from PMS-API-01 (K70) |
| Topics | One `pms.listing.search` topic | A Customer Portal would need a separate flow for the other squad's rooms and could not reuse its types (K64) |
| Squad of a result | The `origin` object (`platform`, `squadCode`, `pmsListingId`) that Squad 9's contract leaves as a proposal for the listing schema | In a PMS answer `platform` would always be `PARTNER`, and the `roomId` of the owning Provider Portal already identifies the room, so `squadCode` alone is enough. The Provider Portal part decides the listing schema |
| Waiting | Search Service waits at most 2 seconds and does not resend, as board task T65 proposed on 23 November | PM5 then applied rule 8.3 to every PMS request, and each search now reads one source chosen by its city, so there are no own-squad results to show while waiting for the PMS |
| City list | Each squad publishes its full city list to the PMS | One more message type, and a city with no shared room would only give empty searches |
| Amenities in `ALL` | A listing qualifies with any one of the selected amenities, as Squad 9's contract read before 29 November | One more selected amenity would show more providers, not fewer, and Squad 10 asked for every selected amenity on one listing in its review of 29 November |
| Subscription end | Rely on the PMS job that withdraws listings every minute | A listing could be answered for up to a minute after its subscription ends, against PM10's check on every cross-platform operation |
| Subscription end | Each result carries a `sharedUntil`, so that a requester drops it from its cache at that instant | A second added field and a filter step in every requester's cache, while the quote already refuses the room at once. A cached page of Squad 9 shows such a room for at most 60 seconds, as after a withdrawal |
| Form of `subscriptionValidTo` | An instant in UTC that each Provider Portal works out from its end date, as this part read before 29 November | Squad 10's Provider Portal stores the end as a date, so every Provider Portal would need the same conversion rule. A date read in the branch's time zone is already how Squad 9's contract reads every date, for example `membership.validUntil` against "today in the branch time zone" (PP-API-06) |
| Form of `subscriptionValidTo` | A date that ends at 00:00 UTC on the next day for every branch | A Tokyo room would stay shared until 09:00 on the next local day, and the rule would differ from every other date of the contracts |

## 🔗 Liên kết kiến thức
- [[technical-documents/pms-contract/00-index|PMS Contract]]
- [[design-rationales/01-pms-plan|PMS Plan, sections 3 to 5]]
- [[assignment-requirements/pms-requirements/01-pms-requirements|PMS Requirements]]
- [Squad 9 API contract 1.0.0 at commit 7fe521c, search and catalogue (PP-API-01 to PP-API-05)](https://github.com/RMIT-Squad-9-System-Architecture/squad-9-room-scanner-api-contract/blob/7fe521c/pp-provided/01-search-catalogue.md)
- [Squad 9 API contract 1.0.0 at commit 7fe521c, conventions (sections 4 to 6 and 8)](https://github.com/RMIT-Squad-9-System-Architecture/squad-9-room-scanner-api-contract/blob/7fe521c/00-conventions.md)
- [Team 18 Decisions Log, K61, K62, K64 and K70](https://github.com/RMIT-Squad-9-System-Architecture/cps-customer-portal-master/blob/main/design-rationales/01-decisions-log.md)
- [Team 18 PR #164, Squad 10's Provider Portal on the frontend container diagram, merged as 4b728d0](https://github.com/RMIT-Squad-9-System-Architecture/cps-customer-portal-master/pull/164)
- [Team 18 search-service data model, Search Cache keys (T25)](https://github.com/RMIT-Squad-9-System-Architecture/cps-customer-portal-master/blob/main/technical-documents/sdd/07-search-service-data-model.md)
