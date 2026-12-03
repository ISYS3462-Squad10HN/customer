---
tags: [api-contract, pms, kafka, booking, milestone-1]
aliases: [PMS Contract Booking, PMS booking operations, Booking Relay contract]
status: proposed
created: 2026-11-29
---
# PMS contract, part 2: booking operations (draft 0.1)

> [!abstract] Summary
> The booking part of the PMS contract between Squad 9 and Squad 10: the Kafka messages that a Customer Portal sends to the PMS module Booking Relay to quote, book and cancel a room of the other squad, the answers it gets, and the outcomes Booking Relay sends it later. The messages mirror the booking messages of Squad 9's API contract 1.0.0 (PP-API-06, PP-API-07, PP-API-08 and the outcome of PP-API-11), so a Customer Portal can run the same saga for its own rooms and for the other squad's rooms. The customer pays on their own portal, and the owning squad records the booking as `PARTNER_COLLECTED` with no escrow (PM13). Only four customer fields cross the PMS. A booking whose result is unknown is answered with `OUTCOME_UNKNOWN` and settled later by an outcome, never by a refund on a timeout (Team 18 K81 to K85). Team 18 wrote this part (T66). Every point is **Proposed by Squad 9** until Squad 10 confirms it.

**Điều hướng:** ⬆ [[technical-documents/pms-contract/00-index|PMS Contract]] · [[technical-documents/pms-contract/01-search-operations|Part 1, search]] · [[design-rationales/01-pms-plan|PMS Plan]] · [[AGENTS|Project Rules]]

## 1. Scope and sources

| Item | Value |
|---|---|
| Part | Booking, answered by the PMS module Booking Relay |
| Written by | Squad 9, Team 18 (Customer Portal), board task T66. Booking Relay is built by Squad 9, Team 17 (PM3), which reviews this part for Squad 9 |
| Requesters | The Customer Portal of each squad. In Squad 9 this is Order Service |
| Responder | The PMS, module Booking Relay, on Machine 5. Booking Relay forwards each request to the Provider Portal that owns the room and returns its answer |
| Not in this part | The messages between Booking Relay and the owning Provider Portal (`pms.reservation.*`). They belong to the Provider Portals part (Team 17), which must carry the same fields and rules (section 12) |
| Level | Ultimo, Kafka only (BE-U09). There is no REST version |
| Status | Proposed by Squad 9 on 2026-11-29. Team 17 reviewed it for Squad 9 on 2026-11-29 (`hai0w0` on PR #6), and this revision applies that review in sections 7, 9, 10, 11 and 12. Section 3 also says that the requester refunds once per order. On 2026-11-30 this part followed part 1 as revised on PR #5 (9d2228d): an `OK` answer has no `error` field (section 4.1), and Booking Relay checks `subscriptionValidTo` when it reads a quote or a create (section 3). Squad 10 reviewed it on 2026-11-30 on PR #6: `ncpz` for its Customer Portal (changes requested) and `Quang6574` for its Provider Portal. This revision applies that review in sections 2, 6, 7, 10 and 11: Booking Relay stores every outcome and can publish it again, a capture at exactly `expiresAt` is accepted. After `ncpz`'s re-review, sections 7 and 9 end a create with `NOT_CREATED` only when the owner guarantees that no create can still commit for the key, so a bare `BOOKING_NOT_FOUND` from Squad 10's Provider Portal stays `OUTCOME_UNKNOWN`; `ncpz` accepted this wording for Squad 10's Customer Portal on 2026-11-30. Section 11 adds `BOOKING_IN_PROGRESS`. On 2026-11-30 Team 17 confirmed three points for Booking Relay (D18-17 to D18-19): section 4.3 has two separate time limits, 10 seconds for forwarding and `sentAt` plus 30 seconds, with 5 seconds of tolerance, for the owner (Team 18 K91); section 7 records when Booking Relay stops resending; section 10 records the operator replay. After `ncpz`'s review of that revision, sections 4.3 and 7 say that time alone never makes a forwarded create fail and that the 35-second bound holds only for an owner whose clock is within the tolerance, and section 10 has the operator check that the person who asks for a replay is authorized for the `squadCode`. On 2026-12-01 Team 20 confirmed the 30-second owner deadline, with 5 seconds of tolerance, for Squad 10's Provider Portal (section 4.3), and Team 17 added to D18-19 who may ask for a replay and where (section 10): the `pms-master` issue carries only the `squadCode` and a request reference, and the order details and results go through a private Microsoft Teams chat. The same day this part followed part 3 (PR #11, Team 17 D18-20): a cancellation that meets no booking on the Provider Portal leg is final only with `keyClosed` `true` (section 8). Then, after Team 19's position on PR #11, which part 3, section 9 also records at dfe14fd, such a cancellation ends a create whose result is still unresolved with `FAILED` and `failureCode` `CANCELLED`, a create already resolved as `CREATED` keeps that result, the requester refunds once in whatever order the messages arrive, and a cancellation that finds the booking needs no flag (sections 3, 7, 8 and 9). After `ncpz`'s review of that revision, section 9 says that an older `CREATED` or `BOOKING_CONFIRMED` that arrives after `BOOKING_CANCELLED` never reopens the order. Later on 2026-12-01 Team 20 gave its M1 position on PR #11, and Team 19 asked part 2 to link it: for M1 a `BOOKING_NOT_FOUND` from Squad 10's Provider Portal stays bare, for a create miss and for a cancellation that arrives before the create (sections 7, 8 and 12); a key counts as accepted only when the owning Provider Portal has durably recorded it, and the subscription end and the owner deadline stay two separate guards on a first write (section 3). Part 3 at c8b51d9 then added the rule for a refusal to a resend, which `ncpz` asked part 2 to mirror: a refusal that answers a resend of a create that Booking Relay already forwarded ends the create only with `keyClosed` `true`, and without the flag the create stays `OUTCOME_UNKNOWN` (sections 3, 4.3, 7, 11 and 12). After `ncpz`'s review of that revision, section 7 says that Booking Relay counts every refusal that it reads after it has sent a resend of the key as a refusal to a resend, because a response does not say which attempt it answers, and section 12, point 10 keeps attempt-level correlation for M2 (sections 4.3, 7, 11 and 12). Squad 10's review decision is still open |
| Shared with part 1 | The envelope (part 1, section 4.1), the shared types (part 1, section 5) and the access rule of part 1, section 4.2 |

| Source | Text |
|---|---|
| BE-U09 | "Communicate with other ecosystems through the Property Management System using a message broker such as Kafka." |
| Both SRSs, section 1 | "every room published for cross-platform sharing becomes visible and bookable on both platforms" |
| CP SRS, section 3, Cross-ecosystem PMS | Provides "Only squad-agreed customer/order fields required by authorized PMS operations." |
| Lecturer, Project Discussion thread 8, 26 November 2026 | "\"no automatic expiry\" applied for pending reservation that is successfully paid by the customer. We are only waiting for it to be approved/rejected by the receptionist." On paying first and refunding when the room is gone: "either way is acceptable, but note that some banking services would refund the money into the customer's bank account after a day or a few hours." |
| PMS plan, sections 3, 5, 7 and 8 | The booking carries only the guest's contact, guest counts and dates (PM7). Booking Relay waits 3 seconds for the owning Provider Portal and resends once after 1 second (PM5). The customer pays on their own portal, and the owning squad records `PARTNER_COLLECTED` (PM13). When a provider's subscription ends, "Booking Relay refuses quotes and bookings with `ROOM_NOT_FOUND`, even if the job that withdraws such rooms every minute has not run yet" (PM10) |
| Team 18 K63, K67 | The squad that collects the payment refunds it when the owning squad rejects or cancels the booking. The quote holds no room: the customer pays first, and the owning Provider Portal checks the rooms when the booking arrives |
| Team 18 K81 to K85 | The answer `OUTCOME_UNKNOWN`, no status lookup topic, when a booking has failed and who refunds, who cancels while the result is unknown, and the deadline of each attempt. Team 18's answers to Team 17's PQ-55, 28 November 2026 |
| Team 18 K91 | On the Provider Portal leg, `deadlineAt` is `sentAt` plus 30 seconds, with 5 seconds of tolerance for clock skew. Booking Relay forwards an attempt only within 10 seconds of its `sentAt`, and every resend keeps the original `deadlineAt`. Replaces the deadline and tolerance of K85 |
| Team 17 D18-17 to D18-19 (PP PR #121) | `hai0w0` on PR #6, 30 November 2026: the two time limits of section 4.3, when Booking Relay stops resending a create (section 7), and the operator replay (section 10) |
| Team 17 D18-19, added on 1 December 2026 (PP PR #124) | `hai0w0` on PR #6, 1 December 2026: the list of who may ask for a replay, the request in a `pms-master` issue with no `orderId`, the order details and results in a private Microsoft Teams chat, and the check of both accounts before any lookup (section 10) |
| Team 20, 1 December 2026 | `Quang6574` on PR #6: confirms `sentAt` plus 30 seconds, with 5 seconds of tolerance, as the owner deadline for Squad 10's Provider Portal (section 4.3) |
| Team 17 D18-20 (PP PR #127) and part 3, sections 8 and 9 (PR #11), both proposed on 1 December 2026 | A `BOOKING_NOT_FOUND` on the Provider Portal leg is final only with `error.details.keyClosed` `true`, for a create miss and for a cancellation that arrives before the create. `hai0w0` on PR #11 asked part 2 to follow it (sections 7, 8, 11 and 12) |
| Team 19, 1 December 2026, and part 3, section 9 at dfe14fd (PR #11) | `ncpz` on PR #11, as Team 19's design position, not an approval: a create whose result is still unresolved when the owner durably closes the same key on a cancellation ends with one `CREATE_RESOLVED` with `FAILED` and `failureCode` `CANCELLED`, not `NOT_CREATED`. A create already resolved as `CREATED` keeps that result, and the cancellation is applied separately. The requester refunds at most once per order, whatever the order in which the cancellation answer and the outcomes arrive. The flag is needed only when a cancellation finds no booking. Team 18 proposed the code on PR #11, and Team 17 wrote the rule into part 3, section 9 (sections 3, 7, 8 and 9) |
| Team 20, M1 position, 1 December 2026 (`Quang6574` on PR #11; part 3, sections 3, 8, 9 and 14) | Until Team 20 stores closed keys durably, a `BOOKING_NOT_FOUND` from Squad 10's Provider Portal on a create miss is bare for M1, and Booking Relay keeps such a create `OUTCOME_UNKNOWN` and keeps reconciling. A cancellation that arrives before any create is committed is recorded, so a later create with that key cannot book, and is answered `BOOKING_NOT_FOUND`; whether that answer carries `keyClosed` `true` is unconfirmed for M1. "First accepted" means accepted and durably recorded by the owning Provider Portal, not only forwarded by Booking Relay. In its comment on Squad 10's API contract PR #9, which `ncpz` recorded on PR #11, Team 20 also agrees that Booking Relay refuses new quotes and creates from the branch-local end of the subscription, even when the requester captured the payment earlier (sections 3, 7, 8 and 12) |
| Team 19, 1 December 2026 (`ncpz` on PR #11) | The subscription end, for a first write, and the original `deadlineAt` plus tolerance stay two separate guards. Neither ends, by itself, a create that Booking Relay has forwarded and that is still unresolved. Reconciliation keeps looking for the result, never reopens a stored result, and never lets a key that the owner has not accepted make a first write outside its window. Access to bookings after the end, settlement and the customer cancellation cutoff stay separate points (sections 3 and 12) |
| Part 3, section 3 at c8b51d9 (PR #11), asked by Team 18 and Team 19 on 1 December 2026 | A refusal that answers a resend of a create that Booking Relay already forwarded can race the commit of the earlier attempt, so it ends the create only when the owning Provider Portal has durably recorded the refusal for the same `pmsBookingId` and says so with `details.keyClosed` `true`. Without the flag the refusal is bare: the create stays `OUTCOME_UNKNOWN` and nobody refunds. Squad 9's Provider Portal sends the flag; Squad 10's refusal of a resend is bare for M1 (part 3, section 14, point 2). `ncpz` asked part 2, section 7 to mirror the rule (section 7) |
| Team 19, 1 December 2026 (`ncpz` on PR #6), after Team 18's M2 point on PR #11 | A response does not say which attempt it answers, so after a resend Booking Relay cannot tell a late bare refusal of the forwarded attempt from a refusal of the resend. For the proposed M1 design, a bare refusal that cannot be attributed to one attempt does not end the create or start a refund, with no change to the wire. Attempt-level reply correlation and checking it at run time stay for M2 (sections 7 and 12) |
| Lecturer, Project Discussion thread 5, 25 November 2026 | "only when an accommodation provider's subscription ends, their rooms are no longer accessible to all platforms joining the PMS." |

## 2. Operations

| ID | Operation | Topics | Mirrors, in Squad 9's contract 1.0.0 | Requirements |
|---|---|---|---|---|
| PMS-API-06 | Price quote of a room of the other squad | `pms.booking.quote.request` and `.response` | PP-API-06 | CP-BOOK-S01, BE-U09 |
| PMS-API-07 | Create a booking | `pms.booking.create.request` and `.response` | PP-API-07 | CP-BOOK-S01, CP-BOOK-S02, CP-MONEY-M01, CP-MONEY-U01 |
| PMS-API-08 | Customer cancellation | `pms.booking.cancel.request` and `.response` | PP-API-08 | CP-MONEY-M03, CP-MONEY-U03 |
| PMS-API-09 | Booking outcome, one-way | `pms.booking.outcome` | PP-API-11 (CP-API-04) | CP-MONEY-S01, CP-MONEY-M02, CP-MONEY-U02 |

There is no status lookup operation (Team 18 K82). `pms.booking.outcome` keeps messages for at least 7 days. Booking Relay stores every outcome before it publishes it (section 10) and publishes it again with the same `outcomeId` on a replay request (operator procedure of section 10, Team 17 D18-19).

The flow of one booking:
1. The customer chooses a room of the other squad from a part 1 answer, with its `roomId` and `squadCode`. The requester asks for a quote (PMS-API-06). Booking Relay forwards it to the owning Provider Portal, which calculates the price.
2. The requester takes the payment from the customer, into its own squad's platform account, before the quote expires (section 3, payment).
3. The requester sends the booking (PMS-API-07) with `payment.mode` `PARTNER_COLLECTED`. The owning Provider Portal checks the rooms again and holds them as `PENDING_APPROVAL`, or rejects the booking.
4. The owning squad's receptionist approves or cancels the booking. Booking Relay sends the decision to the requester as an outcome (PMS-API-09).
5. The customer may cancel (PMS-API-08). When the owning squad rejects or cancels the booking, the requester refunds its own payment.

## 3. Rules for every booking operation

**Who asks whom.** A Customer Portal sends its request to its own squad's broker. Booking Relay reads it, finds the owning squad from the room in the PMS copy, forwards the request to that squad's Provider Portal on that squad's broker (Provider Portals part), and answers on the requester's broker. A requester never talks to the other squad's Provider Portal.

**Rooms of the requesting squad are refused.** The envelope's `squadCode` names the squad that asks, and the payload's `squadCode` names the squad that owns the room, as in part 1. Booking Relay refuses a room whose owner is the requesting squad, or whose `squadCode` does not match the PMS copy, with `ROOM_NOT_FOUND`. A Customer Portal books its own squad's rooms through its own Provider Portal.

**Shared rooms only.** A room can be quoted and booked while it is shared: from its publication until it is withdrawn or its provider's PMS subscription ends (PM10). A booking made while the room was shared continues when the subscription ends, and can still be cancelled (PM11). The lecturer said that "only when an accommodation provider's subscription ends, their rooms are no longer accessible to all platforms joining the PMS" (thread 5, 25 November 2026), which is about the rooms. That bookings made before the end continue is Squad 9's reading, which Team 20 supports subject to the lecturer's confirmation (`ncpz` on PR #11, 2026-12-01; open point 9). It is a separate point from the subscription check below, from settlement (section 10) and from the customer cancellation cutoff (section 8).

**Subscription end (PM10, PMS plan section 8).** Booking Relay checks the subscription as Listing Search does (part 1, section 3). `subscriptionValidTo`, which it reads from the PMS copy (part 1, section 10), is the last day of the provider's subscription, read in the time zone of the room's branch (`branch.city.timeZone`). The subscription covers that whole day and ends at 00:00 on the next day in that time zone. That local time is one instant in UTC. A Provider Portal that also keeps the end as a timestamp, such as `subscriptionExpiresAt`, keeps this same UTC instant (`ncpz` on PR #11, 2026-12-01). Booking Relay compares this end with the time it reads each quote request and each create request, before it forwards anything to the owning Provider Portal. When the subscription has ended, it answers `ROOM_NOT_FOUND` and forwards nothing, even when the PMS job that withdraws such listings every minute has not run yet. Team 20 agrees with this check (`Quang6574`'s position recorded by `ncpz` on PR #11, 2026-12-01).
- A create is checked when Booking Relay reads its first attempt that is within its forwarding window (section 4.3), not at `payment.capturedAt` and not at the quote, because benefits are judged when the booking is created (PM11). A create read after the end is refused even when the customer paid before the end. The requester refunds, as for any rejection of a create (payment, below), and a `CREATE_RESOLVED` outcome with `FAILED` and `failureCode` `ROOM_NOT_FOUND` follows (section 7). This is the same risk as a last room that goes while the customer pays (K67).
- Booking Relay checks only a new quote or create. A later attempt of a create already handled gets the stored result (idempotency, below). Booking Relay does not check its own resends to the owning Provider Portal during reconciliation (section 7) again, because that Provider Portal may already hold the booking, and a booking made while the room was shared continues (PM11). Cancellations (PMS-API-08) and outcomes (PMS-API-09) are not checked.
- **Stored result or first write (part 3, section 3; Team 20 and Team 19 on PR #11, 2026-12-01).** The owning Provider Portal tells two cases apart for every create it reads, a resend included. A key that it has already accepted gets its stored result, booking or refusal, and nothing is checked again. Accepted means durably recorded by the owning Provider Portal, not only forwarded by Booking Relay. A key that it has not accepted is a first write: the owning Provider Portal checks the live subscription before it holds any room (part 3, section 3), and it creates nothing after `deadlineAt` plus the tolerance (section 4.3). So a key that the owner has not accepted never makes a first write after the end of the subscription, even when Booking Relay forwarded an earlier attempt of it in time.
- **Two separate guards.** The end of the subscription guards a first write. The original `deadlineAt` plus 5 seconds guards every attempt (section 4.3). Neither ends, by itself, a create that Booking Relay has forwarded and whose result is still unresolved: Booking Relay keeps reconciling until the owning Provider Portal gives a definitive result (section 7), it never reopens a stored result, and the requester keeps the order pending without a refund.

Example, the Sakura Hotel of part 1, section 3: `subscriptionValidTo` `2026-12-20` and a branch in `Asia/Tokyo`, so the subscription ends at 00:00 on 21 December in Tokyo, which is `2026-12-20T15:00:00Z`. For a branch in Seoul (`Asia/Seoul`, part 1, section 6) with `subscriptionValidTo` `2027-03-31`, the subscription ends at 00:00 on 1 April 2027 in Seoul, which is `2027-03-31T15:00:00Z`. Both cities are 9 hours ahead of UTC all year, so there the end is always 15:00:00 UTC on the last day.

| Booking Relay reads (UTC, 20 December) | What Booking Relay does |
|---|---|
| A quote at 14:59:59 | Forwards it to Squad 10's Provider Portal, which prices it |
| A quote at 15:00:01 | Answers `ROOM_NOT_FOUND` and forwards nothing. The customer cannot pay |
| A create at 15:00:02, for a quote of 14:55:00 paid at 14:59:30 | Answers `ROOM_NOT_FOUND` and forwards nothing. The requester refunds the capture |
| A create forwarded at 14:59:58 and answered `OUTCOME_UNKNOWN` | Keeps resending it to Squad 10's Provider Portal after 15:00:00 until it knows the result (section 7). If that Provider Portal accepted the key, it returns the stored result. If it did not, the key makes no first write after 15:00:00. A refusal of such a resend, such as `SUBSCRIPTION_INACTIVE` after 15:00:00, can race the commit of the attempt of 14:59:58, so it ends the create only with `keyClosed` `true` (section 7, a refusal to a resend; part 3, section 3). Until a definitive result arrives, the order stays pending without a refund |

**Payment (PM13, Team 18 K63).**
- The customer pays on their own portal, into the PayPal platform account of their own squad. The requester captures the payment before it sends the booking (K67), so a booking that arrives is already paid.
- The booking carries `payment.mode` `PARTNER_COLLECTED`. This value exists only in the PMS contract, not in the `PaymentMode` of the squad contracts. The owning Provider Portal holds no escrow, calls no payment API and never receives the payment reference, the gateway or a PayPal account.
- When the owning squad rejects the booking, or either side cancels it, the requester refunds its own capture. No refund or payout is ever sent by the owning squad, so every outcome carries `funds.movement` `NONE` (section 9).
- **One refund per order.** Several messages can end the same order: a rejection of the create, the answer `CANCELLED` to a cancellation, `CREATE_RESOLVED` with `FAILED`, and `BOOKING_CANCELLED`. The requester refunds its capture once per order, on the first of these messages that it reads. The later ones only update the order and never refund again. The cancellation answer and the outcomes come on different topics, so the requester relies on no order between them. Example: a customer cancels while the result of the create is unknown, and the owning Provider Portal never made the booking, so it closes the key on the cancellation (section 8). The requester reads `CANCELLED` with `booking` null, `BOOKING_CANCELLED` with `bookingId` null, and `CREATE_RESOLVED` with `FAILED` and `failureCode` `CANCELLED`, in any order, and it refunds once, on the first of them.
- Cancellation follows the rules of the squad that collected the payment (PP PQ-13). The requester checks its own rules before it sends a cancellation, and the owning Provider Portal accepts every cancellation of an active booking (section 8).
- No money reaches the owning squad's provider inside the system. Booking Relay keeps a settlement record per booking (PMS plan section 7), from which the squads pay what is due outside the sandbox.

**Prices.** The owning Provider Portal calculates the quote and stores it, so the booking uses its stored price. The PMS carries no Premium membership (PMS plan section 3), and a customer's Premium belongs to the squad where they signed up, so a PMS quote has no discount: `discount` is always null and `total` equals `subtotal`.

**The quote holds no room (Team 18 K67).** Rooms are checked and held only when the booking reaches the owning Provider Portal. If the last room has gone while the customer paid, the booking is rejected with `NOT_ENOUGH_ROOMS` and the requester refunds. The lecturer accepts this flow and warns that the refund may take "a day or a few hours" (thread 8).

**Customer data (PM7, BE-M05).** A booking carries only the fields of this table. The routing record of Booking Relay keeps none of them (section 10).

| Field sent | Why the owning squad needs it |
|---|---|
| `customer.fullName` | The receptionist identifies the guest at check-in |
| `customer.email` | The receptionist contacts the guest about the stay, as for the owning squad's own guests (PP-API-07) |
| `customer.phone` | The receptionist contacts the guest on the day of arrival |
| `customer.countryCode` | Country of residence, shown with the reservation as for the owning squad's own guests (PP-API-07) |
| `adults`, `children` | The owning Provider Portal checks `quantity <= adults + children` (CP-BOOK-S02, PP-BOOK-S02) and shows the guest counts to the receptionist |
| `checkIn`, `checkOut`, `quantity` | The stay and the number of rooms to hold |

| Not sent | Why |
|---|---|
| Customer ID of the requesting squad | Booking Relay matches a cancellation by the requesting squad and `orderId`, so the owning squad needs no customer identifier. The requester checks that its customer owns the order before it sends a cancellation |
| Membership | The PMS carries no Premium membership (PMS plan section 3), so the quote has no discount |
| Passport number, birthday, password, card data, PayPal account | Never sent through the PMS (PMS plan section 3, BE-M05) |

**Identifiers.**

| Identifier | Type | Issued by | Rule |
|---|---|---|---|
| `orderId` | string (UUID) | The requester | The requester's order. Booking Relay identifies a booking by the envelope's `squadCode` together with `orderId`, so two squads may never collide |
| `quoteId` | string (UUID) | The owning Provider Portal | From PMS-API-06 |
| `pmsBookingId` | string, at most 64 characters | Booking Relay | The PMS booking reference, issued when Booking Relay first reads an attempt of a create. Squad 9 proposes a UUID string. Requesters treat it as opaque. It is in every create and cancel answer and in every outcome. A requester that never received an answer matches outcomes by `orderId` |
| `bookingId` | string (UUID) or null | The owning Provider Portal | The owning squad's booking. Null until the owning Provider Portal has created the booking |

**Idempotency.** A create is handled once per requesting squad and `orderId`, and a cancellation once per requesting squad and `orderId`. A resend, or a later attempt with the same `correlationId`, returns the stored result (rule 8.3 of Squad 9's contract). Booking Relay forwards a create to the owning Provider Portal with the same key on every resend, so the owning Provider Portal never holds rooms twice.

## 4. Messages and topics

### 4.1 Envelope

Every message uses the envelope of part 1, section 4.1. As there, `error` is an object, only when `status` is `ERROR` (rule 8.2 of Squad 9's contract). An `OK` response has no `error` field, so the `OK` examples of this part have none. The `type` values of this part are `QuoteRequest`, `Quote`, `BookingRequest`, `BookingResult`, `CancellationRequest`, `CancellationResult` and `BookingOutcome`. The first, second and last are the names of Squad 9's contract, so Squad 9 reuses its types with the changes marked **Changed** or **Added** below. `BookingResult` and `CancellationResult` are new, because the answer of the PMS may be `OUTCOME_UNKNOWN` (section 7). An outcome is a one-way message: its `correlationId` is the `outcomeId`, its `squadCode` is the squad that made the booking, and it has no `replyTo`, `attempt`, `status` or `error`.

### 4.2 Topics

Each topic exists on the broker of each squad (PMS plan section 5). The consumer creates the topic (rule 8.4 of Squad 9's contract): the PMS creates the three request topics, and each Customer Portal creates the three response topics and `pms.booking.outcome` on its own broker. Every topic has 3 partitions.

| Topic | Producer | Consumer | Created by | Key | Payload | Operation |
|---|---|---|---|---|---|---|
| `pms.booking.quote.request` | Customer Portal of each squad; in Squad 9, Order Service | PMS, Booking Relay | PMS | `roomId` | `QuoteRequest` | PMS-API-06 |
| `pms.booking.quote.response` | PMS, Booking Relay | The Customer Portal that asked | That Customer Portal | `roomId` | `Quote` | PMS-API-06 |
| `pms.booking.create.request` | Customer Portal of each squad | PMS, Booking Relay | PMS | `orderId` | `BookingRequest` | PMS-API-07 |
| `pms.booking.create.response` | PMS, Booking Relay | The Customer Portal that asked | That Customer Portal | `orderId` | `BookingResult` | PMS-API-07 |
| `pms.booking.cancel.request` | Customer Portal of each squad | PMS, Booking Relay | PMS | `orderId` | `CancellationRequest` | PMS-API-08 |
| `pms.booking.cancel.response` | PMS, Booking Relay | The Customer Portal that asked | That Customer Portal | `orderId` | `CancellationResult` | PMS-API-08 |
| `pms.booking.outcome` | PMS, Booking Relay | The Customer Portal that made the booking | That Customer Portal | `orderId` | `BookingOutcome` | PMS-API-09 |

Create, cancel and outcome use `orderId` as key, not `bookingId` as in Squad 9's contract, because a booking whose result is unknown has no `bookingId` yet (section 7). The key keeps every message of one order in order on one partition.

**Access.** The PMS user of part 1, section 4.2 may also create and read the three request topics of this part and write the three response topics and `pms.booking.outcome`. Squad 9's Order Service may write the three request topics and create and read the three response topics and `pms.booking.outcome`. Booking messages are small, so the quota of part 1, section 4.4 is enough.

### 4.3 Timing and resends (PM5, Team 18 K85 and K91)

- A requester follows rule 8.3 of Squad 9's contract for every request of this part: it waits 10 seconds for an answer, resends after 2, 4 and 8 seconds with a new `messageId`, the same `correlationId` and `attempt` increased by 1, and makes **at most four attempts**. It resends on a timeout, or on an `ERROR` whose `retryable` is true. The Customer Portals of both squads keep this limit, because Booking Relay relies on `attempt` 4 being the last (section 7).
- Booking Relay waits 3 seconds for the owning Provider Portal and resends to it once after 1 second, so it answers within 7 seconds, inside one attempt of the requester.
- Every attempt has two separate time limits, both counted from the `sentAt` of the attempt that Booking Relay handles (Team 18 K91; Team 17 agreed as D18-17 on PR #6, 2026-11-30):
  - **Forwarding window, 10 seconds.** Booking Relay forwards an attempt to the owning Provider Portal only while it is within 10 seconds of the attempt's `sentAt`. This is how long the requester waits for one attempt (rule 8.3), so after it nobody waits for the answer.
  - **Owner deadline, 30 seconds.** Booking Relay sets `deadlineAt` to the attempt's `sentAt` plus 30 seconds and passes it unchanged to the owning Provider Portal. The owning Provider Portal creates nothing after `deadlineAt`, with a tolerance of 5 seconds for clock skew. An owner whose clock is within the tolerance therefore creates nothing later than 35 seconds after `sentAt`. An owner whose clock is outside the tolerance may create later (section 7).
- Every resend of a create from Booking Relay to the owning Provider Portal keeps the key `pmsBookingId` and the original `deadlineAt`: the resend after 1 second, and every resend in reconciliation (section 7). The first resend in reconciliation comes about 1 minute after the create, when `deadlineAt` and the tolerance have passed. An owning Provider Portal whose clock is within the tolerance can then only return its stored result or `BOOKING_NOT_FOUND`, so the resend cannot create a booking.
- The owner deadline does not change the rules of section 7 for when a create ends. A bare `BOOKING_NOT_FOUND` from Squad 10's Provider Portal still leaves the result `OUTCOME_UNKNOWN`. A rejection that the owning Provider Portal returns with a code of section 11, and a `BOOKING_NOT_FOUND` from an owner that gives the guarantee of section 7, still end the create with `FAILED`. A rejection that answers a resend of the create ends it only with `keyClosed` `true`, and so does any rejection that Booking Relay reads after it has sent a resend, because a response does not say which attempt it answers (section 7, a refusal to a resend).
- Booking Relay forwards one attempt that is within its forwarding window. It neither forwards nor answers an attempt that is already past its window when Booking Relay reads it, because the requester has already sent the next attempt with the same `correlationId`. Later attempts get the current result.
- Nothing else changes: the requester's timing, Booking Relay's answer within 7 seconds, and `DEADLINE_EXPIRED` when attempt 4 was past its forwarding window before any attempt was forwarded (section 7).
- Time alone never makes a forwarded create fail. Booking Relay sends `FAILED` for a create that it forwarded only on a definitive result from the owning Provider Portal (section 7). For an owner whose clock is within the tolerance, the longer owner deadline does not delay that result, because the first resend in reconciliation comes about 1 minute after the create, when the 35 seconds have passed. For an owner whose clock may be outside the tolerance, no time limit ends the create: a bare `BOOKING_NOT_FOUND` from Squad 10's Provider Portal leaves the result `OUTCOME_UNKNOWN` (section 7).
- The owning Provider Portal may now create a booking up to 35 seconds after `sentAt` when its clock is within the tolerance, or later when it is not, while the requester already has `OUTCOME_UNKNOWN`. That order stays paid, without a refund, and waits for `CREATE_RESOLVED` (section 7).
- Every machine of both squads that sends or reads these topics synchronises its clock over NTP. Squad 9's machines on GCP use Google's NTP service.
- **Squad 10's Provider Portal.** Team 20 (`Quang6574`) asked for a looser limit on this leg than the earlier 10 seconds and 2 seconds, and confirmed 30 seconds and 5 seconds for its Provider Portal on 2026-12-01 (PR #6, answering `ncpz`'s question of 2026-11-30). The owner deadline is therefore the same for the Provider Portals of both squads. The confirmation changes nothing else: the 10-second forwarding window and the requester's timing stay as they are, and a bare `BOOKING_NOT_FOUND` from Squad 10's Provider Portal still leaves the result `OUTCOME_UNKNOWN`, so the requester keeps the order pending without a refund (section 7). The agreed timing does not make that reply definitive (`ncpz` on PR #6, 2026-12-01).

Example: the PMS is down from second 0 to second 13. Attempt 1 is sent at second 0, and its forwarding window ends at second 10, so Booking Relay skips it. Attempt 2 is sent at second 12 and can be forwarded until second 22, so Booking Relay forwards it. Its `deadlineAt` is second 42, so the owning Provider Portal can still create the booking until second 42, plus 5 seconds of tolerance.

A quote changes nothing. After the fourth attempt of a quote the requester shows an error and the customer can ask again; nothing is reconciled.

## 5. Shared types

The types of part 1, section 5 (`Money`, `CityRef`, `BranchRef`) are used unchanged. This part also copies these types from Squad 9's contract (`01-shared-types.md`):

| Type | Values | Use in this part |
|---|---|---|
| `BookingStatus` | `PENDING_APPROVAL`, `CONFIRMED`, `CANCELLED` | Status of the owning squad's booking |
| `CancelledBy` | `CUSTOMER`, `RECEPTIONIST` | Who cancelled |
| `FundsMovement` | `NONE`, `RETURN_PAYOUT`, `ESCROW_RELEASE`, `ESCROW_REFUND` | Always `NONE` (section 3, payment) |
| `FundsStatus` | `NOT_APPLICABLE`, `PENDING`, `SUCCEEDED`, `FAILED` | Always `NOT_APPLICABLE` |

Types added by this part:

| Type | Values | Rule |
|---|---|---|
| `PmsPaymentMode` | `PARTNER_COLLECTED` | The squad that asks collected the payment (PM13) |
| `PmsPaymentStatus` | `CAPTURED` | The payment was captured into the requesting squad's platform account |
| `CreateResult` | `CREATED`, `OUTCOME_UNKNOWN`, `FAILED` | `CREATED` or `OUTCOME_UNKNOWN` in a create answer; `CREATED` or `FAILED` in a `CREATE_RESOLVED` outcome (section 7) |
| `CancelResult` | `CANCELLED`, `OUTCOME_UNKNOWN` | In a cancellation answer |
| `PmsOutcomeType` | `BOOKING_CONFIRMED`, `BOOKING_CANCELLED`, `CREATE_RESOLVED` | The first two as in CP-API-04. `CREATE_RESOLVED` is added. `FUNDS_UPDATED` of CP-API-04 is never sent, because the owning squad moves no money |

`PmsBooking` is `Booking` of PP-API-07 with these differences, so a requester reuses its booking type:

| Field | Type | Rule in a PMS answer |
|---|---|---|
| `bookingId` | string (UUID) | The owning squad's booking |
| `orderId` | string (UUID) | The requester's order |
| `status` | BookingStatus | |
| `provider.providerId`, `provider.name` | string (UUID), string | |
| `branch` | BranchRef | With `city.timeZone`, so the requester shows local dates |
| `roomId`, `roomName` | string (UUID), string | |
| `checkIn`, `checkOut` | date | |
| `quantity`, `adults`, `children` | integer | |
| `total` | Money | The quote `total` |
| `discount` | null | **Changed:** always null (section 3, prices) |
| `cancelledBy` | CancelledBy or null | |
| `cancellationReason` | string or null | Up to 500 characters |
| `paymentReference` | null | **Changed:** always null, because the owning squad never receives the payment reference |
| `funds` | object | `movement` `NONE`, `status` `NOT_APPLICABLE`, and null `amount`, `reference` and `failureReason` |
| `createdAt`, `updatedAt` | timestamp | |
| `squadCode` | string | **Added.** The squad that owns the room |

## 6. PMS-API-06 Price quote

The customer chose a room of the other squad and its stay. The owning Provider Portal calculates the price and checks that enough rooms are free for those nights; this is the first check of availability, because part 1 answers carry none (part 1, section 3).

**Request** `QuoteRequest` on `pms.booking.quote.request`, the fields of PP-API-06 without the membership:

| Field | Type | Required | Rule |
|---|---|---|---|
| `roomId` | string (UUID) | yes | From a part 1 answer |
| `squadCode` | string | yes | **Added.** The squad that owns the room, from the same part 1 answer |
| `checkIn`, `checkOut` | date | yes | `checkIn` not before today in the branch time zone; `checkOut` after `checkIn`; at most 30 nights |
| `quantity` | integer | yes | 1 to 20 |
| `membership` | | not sent | **Changed:** the PMS carries no membership (section 3, prices) |

**Response** `Quote`, the fields of PP-API-06 with `squadCode`:

| Field | Type | Rule in a PMS answer |
|---|---|---|
| `quoteId` | string (UUID) | Issued and stored by the owning Provider Portal |
| `roomId` | string (UUID) | |
| `squadCode` | string | **Added.** The squad that owns the room |
| `checkIn`, `checkOut` | date | |
| `nights` | integer | |
| `quantity` | integer | |
| `pricePerNight` | Money | Base price set by the owning provider |
| `subtotal` | Money | `pricePerNight × nights × quantity` |
| `discount` | null | Always null |
| `total` | Money | Equal to `subtotal` |
| `expiresAt` | timestamp | Set by the owning Provider Portal. Squad 9's Provider Portal uses 15 minutes after the quote was created |

The quote holds no room (section 3). The requester must capture the payment at or before `expiresAt` (section 7).

Example: a Squad 9 customer quotes one Standard Double Room of Sakura Hotel in Tokyo, a Squad 10 room from part 1, for 24 to 27 December 2026.

```json
{
  "messageId": "1a7c3e9b-4d2f-4a6e-8b1c-5f0d7a3e9c26",
  "correlationId": "7e2b9d4f-6a1c-4f8e-b5d3-2c9a0e7f4b18",
  "type": "QuoteRequest",
  "version": 1,
  "source": "CP",
  "squadCode": "SQUAD-9",
  "replyTo": "pms.booking.quote.response",
  "attempt": 1,
  "sentAt": "2026-11-30T09:00:00Z",
  "payload": {
    "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
    "squadCode": "SQUAD-10",
    "checkIn": "2026-12-24",
    "checkOut": "2026-12-27",
    "quantity": 1
  }
}
```

```json
{
  "messageId": "3c9f1a7e-8b4d-4e2c-a6f0-9d5b1e3a7c52",
  "correlationId": "7e2b9d4f-6a1c-4f8e-b5d3-2c9a0e7f4b18",
  "type": "Quote",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-11-30T09:00:01Z",
  "status": "OK",
  "payload": {
    "quoteId": "9b4e7c2a-1f6d-4a8b-b3e5-7c0d2f9a6e14",
    "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
    "squadCode": "SQUAD-10",
    "checkIn": "2026-12-24",
    "checkOut": "2026-12-27",
    "nights": 3,
    "quantity": 1,
    "pricePerNight": { "currency": "USD", "value": "120.00" },
    "subtotal": { "currency": "USD", "value": "360.00" },
    "discount": null,
    "total": { "currency": "USD", "value": "360.00" },
    "expiresAt": "2026-11-30T09:15:00Z"
  }
}
```

Errors: `ROOM_NOT_FOUND`, `INVALID_DATE_RANGE`, `INVALID_QUANTITY`, `NOT_ENOUGH_ROOMS`, `BOOKING_UNAVAILABLE` (section 11).

## 7. PMS-API-07 Create a booking

**Request** `BookingRequest` on `pms.booking.create.request`, key `orderId`, the fields of PP-API-07 with these changes:

| Field | Type | Required | Rule |
|---|---|---|---|
| `orderId` | string (UUID) | yes | The requester's order; the idempotency key with the envelope's `squadCode` |
| `quoteId` | string (UUID) | yes | From PMS-API-06 |
| `customer.fullName` | string | yes | 1 to 120 characters |
| `customer.email` | string | yes | Contact email for the receptionist |
| `customer.phone` | string (E.164) | yes | |
| `customer.countryCode` | string | yes | Country of residence, ISO-3166-1 alpha-2 |
| `customer.customerId` | | not sent | **Changed:** see section 3, customer data |
| `membership` | | not sent | **Changed:** see section 3, prices |
| `roomId` | string (UUID) | yes | Same as the quote |
| `squadCode` | string | yes | **Added.** Same as the quote |
| `checkIn`, `checkOut` | date | yes | Same as the quote |
| `quantity` | integer | yes | Same as the quote |
| `adults` | integer | yes | At least 1 |
| `children` | integer | yes | At least 0 |
| `payment.mode` | PmsPaymentMode | yes | **Changed:** `PARTNER_COLLECTED` |
| `payment.status` | PmsPaymentStatus | yes | **Changed:** `CAPTURED` |
| `payment.amount` | Money | yes | Equal to the quote `total` |
| `payment.capturedAt` | timestamp | yes | Time the requester's gateway confirmed the capture |
| `payment.gateway`, `payment.reference`, `payment.payoutReceiver` | | not sent | **Changed:** the owning squad calls no payment API (section 3, payment) |

**Rules**, as PP-API-07:
- `quantity <= adults + children` (CP-BOOK-S02, PP-BOOK-S02). The requester checks it in its form, and the owning Provider Portal checks it again.
- The owning Provider Portal accepts a booking whose quote expired after the capture, as long as `payment.capturedAt` is not after the quote's `expiresAt`, as PP-API-07 does. This saves a refund when the customer pays at minute 14 and the booking arrives at minute 16.
- The owning Provider Portal checks the rooms again inside the transaction that holds them, so two bookings never take the last room. On success the booking is `PENDING_APPROVAL` and the rooms are held with no expiry until the receptionist decides (CP-BOOK-S02, PP-BOOK-S02, thread 8).

**Response** `BookingResult` on `pms.booking.create.response`

| Field | Type | Rule |
|---|---|---|
| `result` | CreateResult | `CREATED` or `OUTCOME_UNKNOWN` |
| `orderId` | string (UUID) | From the request |
| `pmsBookingId` | string | Section 3, identifiers |
| `booking` | PmsBooking or null | The booking, with `status` `PENDING_APPROVAL`, when `result` is `CREATED`; null when `result` is `OUTCOME_UNKNOWN` |

A rejection is an error response (section 11), as in PP-API-07. Its `error.details` carries `orderId` and `pmsBookingId`.

**A booking whose result is unknown (Team 18 K81 to K84, PMS plan section 5).** The owning Provider Portal may create the booking just before the deadline while its answer is lost, or the PMS may restart before the answer arrives. A timeout is never a failure and never a cancellation.

| Situation | What Booking Relay does | What the requester does |
|---|---|---|
| Booking Relay has no definitive answer from the owning Provider Portal after 7 seconds: the owning Provider Portal has not answered, or it answered with a `BOOKING_NOT_FOUND` that does not end the create (finality of `NOT_CREATED`, below), or with a bare refusal of a resend (a refusal to a resend, below) | Answers with envelope `status` `OK`, `result` `OUTCOME_UNKNOWN` and `booking` null. This is not an error, so it carries no `error` and the requester does not resend (K81). It then resends the create to the owning Provider Portal every minute for 30 minutes, then about every 10 minutes until it returns a definitive result (K83). On this Provider Portal leg the key is `pmsBookingId`, the same on every resend. The owning Provider Portal returns its stored result, or `BOOKING_NOT_FOUND` if it holds no booking for that `pmsBookingId` | Keeps the payment and waits for `CREATE_RESOLVED` on `pms.booking.outcome`. It does not refund (K83) |
| The requester gets no answer to any of its four attempts, for example because the PMS is down | Reads the attempts when it is back. It forwards an attempt that is within its forwarding window, or sends `CREATE_RESOLVED` with `FAILED` when attempt 4 was already past its forwarding window and no attempt was forwarded (K85, K91, section 4.3) | Treats the result as unknown, as in the row above: it keeps the payment and waits for the outcome (K83) |
| The customer cancels while the result is unknown | Forwards the cancellation by key (section 8). If the owning Provider Portal holds the booking, it cancels it and returns it with `status` `CANCELLED`: a normal cancellation, final without any flag, and the result of the create is `CREATED`. If it holds no booking, it records the cancelled key, so a create that arrives later makes no booking. Only this case needs the flag: the cancellation is final only when the owner's `BOOKING_NOT_FOUND` carries `details.keyClosed` `true`, and the create then ends with `FAILED` and `failureCode` `CANCELLED` (below, and section 8) | Sends the cancellation only when the customer asks for it. It never cancels by itself (K84) |

**Every create ends with one `CREATE_RESOLVED` outcome.** When Booking Relay knows the final result of a create, it sends `CREATE_RESOLVED` on `pms.booking.outcome` (section 9), also when it has already answered the create in time. A requester applies the first definitive create result it reads, whether it comes in the answer or the outcome. `OUTCOME_UNKNOWN` leaves the result pending. This also settles an order whose answer was lost, for example when the requester stopped waiting after its fourth attempt.
- `CREATED`: the owning Provider Portal holds the booking, which is in `booking`.
- `FAILED`: the owning Provider Portal holds no booking for this order and never will. `failureCode` says why: the rejection code of section 11 when the owning Provider Portal or Booking Relay rejected the create (a rejection that answers a resend counts only with `keyClosed` `true`, below), `NOT_CREATED` when the owning Provider Portal answered a resend of the create with `BOOKING_NOT_FOUND` for the `pmsBookingId` after the deadline and guarantees that no create can still commit for that key, `DEADLINE_EXPIRED` when attempt 4 was past its forwarding window before Booking Relay forwarded any attempt (K83, K85, section 4.3), or `CANCELLED` when the customer's cancellation ended the create before any booking was made: Booking Relay had not forwarded the create yet, or the owning Provider Portal answered the cancellation with `BOOKING_NOT_FOUND` and `details.keyClosed` `true` while the result of the create was still unresolved (section 8).

Booking Relay sends `FAILED` only on a definitive result from the owning Provider Portal (a rejection of the attempt that it forwarded, read before it sent any resend, a rejection of a resend with `keyClosed` `true`, or a `BOOKING_NOT_FOUND` with `keyClosed` `true` to a resend of the create or to a cancellation), or when it can prove that it never forwarded the create: its own rejection, `DEADLINE_EXPIRED`, or `CANCELLED` before forwarding. Time alone never makes a forwarded create fail (section 4.3).

The requester refunds its own capture on `FAILED` (K63, K67), once per order (section 3, payment).

**A cancellation and the result of the create (Team 19 on PR #11; part 3, section 9).** Booking Relay sends only one `CREATE_RESOLVED` for a create (K88), so a result that it has sent never changes.
- The owning Provider Portal answers the cancellation with `BOOKING_NOT_FOUND` and `details.keyClosed` `true` while the result of the create is still unresolved: the create can never commit. Booking Relay ends it with one `CREATE_RESOLVED` with `FAILED` and `failureCode` `CANCELLED`, not `NOT_CREATED`, because the customer's cancellation closed the key. It answers the cancellation `CANCELLED` with `booking` null (section 8).
- The create was already resolved as `CREATED`, or the cancellation finds the booking: the result of the create is `CREATED` and stays. The cancellation is a normal cancellation of that booking, answered `CANCELLED` with the booking and followed by `BOOKING_CANCELLED` (section 8). It needs no flag.
- The create was already resolved as `FAILED`: that result stays, and no second `CREATE_RESOLVED` follows.

The requester refunds at most once per order, whatever the order in which the cancellation answer and the outcomes arrive (section 3, payment).

**Finality of `NOT_CREATED`.** A `BOOKING_NOT_FOUND` reply on the Provider Portal leg is terminal only when the owner guarantees that no delayed or already-running create can commit for that `pmsBookingId`, including a create started before its deadline or a clock outside the allowed tolerance. A longer deadline does not establish that guarantee. Part 3, section 8 names the reply that carries the guarantee: `error.details.keyClosed` `true`, sent only after the owner has committed a closed record for the key (Team 17 D18-20). A `BOOKING_NOT_FOUND` without it is bare.

- Squad 9's Provider Portal (Team 17, D18-14) commits a closed record for the key before answering `BOOKING_NOT_FOUND`. A later create with that key finds the closed record and cannot book. If the create is still running, Relay continues reconciliation or, for a customer cancellation, retries on `BOOKING_IN_PROGRESS`.
- Squad 10's Provider Portal (`Quang6574` on PR #6, 2026-11-30) stores no closed record. It creates nothing after `deadlineAt` plus the tolerance for clock skew (section 4.3), with its clocks synchronised over NTP, and it records a cancellation that arrives before the create. Team 20 confirmed that no delayed or already-running create can commit after its `BOOKING_NOT_FOUND` while its clock is within the tolerance, also for a create that started before its deadline, but not when its clock is outside the tolerance, which only NTP synchronisation can prevent. A bare `BOOKING_NOT_FOUND` from Squad 10's Provider Portal therefore leaves the result `OUTCOME_UNKNOWN` (`ncpz` on PR #6, 2026-11-30). Relay continues reconciliation for the same key. The requester keeps the order pending and does not refund until it receives a definitive result.
- **Squad 10's Provider Portal for M1 (`Quang6574` on PR #11, 2026-12-01; part 3, sections 8 and 14).** Team 20 does not guarantee `keyClosed` `true` on a create miss for M1. Until it stores closed keys durably (part 3, open point 2), its `BOOKING_NOT_FOUND` to a resend of a create is bare: Booking Relay keeps the create `OUTCOME_UNKNOWN` and keeps reconciling, and it sends no `CREATE_RESOLVED` with `NOT_CREATED`. Team 19 treats it the same way for Squad 10's Customer Portal (`ncpz` on PR #11). This changes nothing for Squad 9's Provider Portal.

Team 17 agreed to this for Booking Relay on 2026-11-30 (D18-18 on PR #6). After a bare `BOOKING_NOT_FOUND` from Squad 10's Provider Portal, Booking Relay keeps resending the create, every minute for 30 minutes and then about every 10 minutes, until it gets a definitive result, such as `CREATED`, or `CANCELLED` when the customer cancels. Every resend keeps the key and the original `deadlineAt` (section 4.3).

**A refusal to a resend (part 3, section 3; Team 18 and Team 19 on PR #11, 2026-12-01).** A resend of a create, the one after 1 second or one in reconciliation, can reach the owning Provider Portal while an earlier attempt of the same key is still running there. A refusal of that resend, for example `SUBSCRIPTION_INACTIVE` after the end of the subscription (section 3), can then race the commit of the earlier attempt. So a refusal that answers a resend of a create that Booking Relay already forwarded ends the create only when the owning Provider Portal has durably recorded the refusal for the same `pmsBookingId`, so that no competing create can commit, and says so with `error.details.keyClosed` `true`, with the same meaning as for `BOOKING_NOT_FOUND` above.
- **With the flag** the refusal is definitive. Booking Relay ends the create with `FAILED` and the code that it passes on to the requester as its `failureCode` (part 3, section 13 sends `SUBSCRIPTION_INACTIVE` and `LISTING_NOT_PUBLISHED` as `ROOM_NOT_FOUND`): as the error answer to the create when it still answers within 7 seconds, and in `CREATE_RESOLVED` in every case.
- **Without the flag** the refusal is bare, like a bare `BOOKING_NOT_FOUND`: Booking Relay answers `OUTCOME_UNKNOWN`, or keeps that answer, and keeps reconciling with the same key and the original `deadlineAt`. The requester keeps the order pending without a refund until a definitive result arrives.
- **Squad 9's Provider Portal sends the flag.** It records every refusal of a create as the stored result of the key before it answers, and a resend that arrives while an earlier attempt of the key is still running gets a retryable answer, never a refusal (part 3, section 3).
- **Squad 10's Provider Portal, M1.** It does not persist a separate rejection record (`Quang6574` on PR #6, 2026-11-30) and has not confirmed the flag, so for M1 its refusal of a resend is bare (part 3, section 14, point 2; `ncpz` on PR #11).
- **A refusal that Booking Relay cannot attribute to one attempt (`ncpz` on PR #6, 2026-12-01; Team 18 on PR #11).** A response on the Provider Portal leg does not say which attempt it answers: `attempt` is on requests only (part 1, section 4.1), and a resend keeps the `correlationId` (rule 8.3) and the `pmsBookingId`. So once Booking Relay has sent a resend of a key, it cannot tell a late refusal of the forwarded attempt from a refusal of the resend. Booking Relay therefore counts every refusal of a key that it reads after it has sent a resend of that key as a refusal to a resend: without `keyClosed` `true` it is bare, the create stays `OUTCOME_UNKNOWN`, and nobody refunds until a definitive result arrives. Booking Relay forwards only one attempt of the requester (section 4.3), so more than one attempt of a key can be in flight only after it has sent a resend. A refusal that Booking Relay reads before it sends any resend answers the forwarded attempt and stays definitive. This changes nothing on the wire, and nothing for Squad 9's Provider Portal, whose refusals carry the flag. A response that says which attempt it answers, and a check of this at run time, stay for M2 (section 12, point 10).
- A create that Booking Relay can prove it never forwarded is not affected. Booking Relay's own `ROOM_NOT_FOUND` at the end of the subscription (section 3) is final, because no attempt of the key reached the owning Provider Portal.

The example is the last row of the Tokyo table of section 3: an attempt forwarded at 14:59:58, and a resend after 15:00:00 that Squad 10's Provider Portal refuses with `SUBSCRIPTION_INACTIVE` and no `keyClosed`. Booking Relay cannot tell whether the first attempt booked the room, so it keeps reconciling, and the customer is not refunded until a definitive result arrives.

**`BOOKING_NOT_FOUND` on the two legs.** A booking crosses two legs, and both use the code `BOOKING_NOT_FOUND` when the responder holds no booking for the key, with a different key on each leg:

| Leg | Between | Key | Where `BOOKING_NOT_FOUND` is used |
|---|---|---|---|
| Customer Portal leg | The requester and Booking Relay (this part) | `orderId`, with the envelope's `squadCode` | Booking Relay answers a cancellation of an order that the requesting squad never booked (sections 8 and 11) |
| Provider Portal leg | Booking Relay and the owning Provider Portal (Provider Portals part) | `pmsBookingId` | The owning Provider Portal answers a resend of a create that it never made (table above), or a cancellation that finds no booking (section 8) |

Booking Relay never passes the Provider Portal leg's `BOOKING_NOT_FOUND` on to the requester. It ends the create with `FAILED` only after the terminal condition above is met: `failureCode` `NOT_CREATED` when the answer with `keyClosed` `true` is to a resend of the create, `CANCELLED` when it is to a cancellation (section 8).

Example: the booking of the quote above. The customer paid 360.00 USD at 09:04:40.

```json
{
  "messageId": "8d4a2f6c-1e9b-4c7a-9f3e-6b0d4a8c2e71",
  "correlationId": "2f6c8a1e-5d3b-4a9f-8e7c-1b4d6f0a9c35",
  "type": "BookingRequest",
  "version": 1,
  "source": "CP",
  "squadCode": "SQUAD-9",
  "replyTo": "pms.booking.create.response",
  "attempt": 1,
  "sentAt": "2026-11-30T09:05:00Z",
  "payload": {
    "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
    "quoteId": "9b4e7c2a-1f6d-4a8b-b3e5-7c0d2f9a6e14",
    "customer": {
      "fullName": "Linh Nguyen",
      "email": "linh.nguyen@mail.example",
      "phone": "+84901234567",
      "countryCode": "VN"
    },
    "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
    "squadCode": "SQUAD-10",
    "checkIn": "2026-12-24",
    "checkOut": "2026-12-27",
    "quantity": 1,
    "adults": 2,
    "children": 0,
    "payment": {
      "mode": "PARTNER_COLLECTED",
      "status": "CAPTURED",
      "amount": { "currency": "USD", "value": "360.00" },
      "capturedAt": "2026-11-30T09:04:40Z"
    }
  }
}
```

Answer when the owning Provider Portal created the booking in time:

```json
{
  "messageId": "4b1e7d3a-9f2c-4e6b-8a5d-3c7f1e9b0d68",
  "correlationId": "2f6c8a1e-5d3b-4a9f-8e7c-1b4d6f0a9c35",
  "type": "BookingResult",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-11-30T09:05:02Z",
  "status": "OK",
  "payload": {
    "result": "CREATED",
    "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
    "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94",
    "booking": {
      "bookingId": "e1c7a4d9-3b6f-4e2a-8d5c-9f0b2a6e7c31",
      "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
      "status": "PENDING_APPROVAL",
      "provider": { "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17", "name": "Sakura Hotel" },
      "branch": {
        "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
        "name": "Sakura Hotel Shinjuku",
        "address": "3-12-1 Shinjuku, Shinjuku-ku",
        "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" }
      },
      "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
      "roomName": "Standard Double Room",
      "checkIn": "2026-12-24",
      "checkOut": "2026-12-27",
      "quantity": 1,
      "adults": 2,
      "children": 0,
      "total": { "currency": "USD", "value": "360.00" },
      "discount": null,
      "cancelledBy": null,
      "cancellationReason": null,
      "paymentReference": null,
      "funds": { "movement": "NONE", "status": "NOT_APPLICABLE", "amount": null, "reference": null, "failureReason": null },
      "createdAt": "2026-11-30T09:05:01Z",
      "updatedAt": "2026-11-30T09:05:01Z",
      "squadCode": "SQUAD-10"
    }
  }
}
```

Answer when the owning Provider Portal has not answered after 7 seconds (payload only; the envelope is as above, with `sentAt` `2026-11-30T09:05:07Z`):

```json
{
  "result": "OUTCOME_UNKNOWN",
  "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
  "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94",
  "booking": null
}
```

Errors: `ROOM_NOT_FOUND`, `QUOTE_NOT_FOUND`, `QUOTE_EXPIRED`, `QUOTE_MISMATCH`, `QUANTITY_EXCEEDS_GUESTS`, `PAYMENT_NOT_COMPLETED`, `PAYMENT_AMOUNT_MISMATCH`, `NOT_ENOUGH_ROOMS` (section 11). None is retryable. A create has no `BOOKING_UNAVAILABLE`: when the PMS cannot handle a create, it does not answer, and the rules of the unknown result apply.

## 8. PMS-API-08 Customer cancellation

The customer cancels a booking of the other squad's room, including one whose result is still unknown (K84).

**Request** `CancellationRequest` on `pms.booking.cancel.request`, key `orderId`:

| Field | Type | Required | Rule |
|---|---|---|---|
| `orderId` | string (UUID) | yes | **Changed:** the key of the cancellation, instead of `bookingId`, so that a booking whose result is unknown can be cancelled |
| `pmsBookingId` | string | no | **Added.** Sent when the requester has it |
| `bookingId` | string (UUID) | no | Sent when the requester has it |
| `customerId` | | not sent | **Changed:** see section 3, customer data |
| `reason` | string | no | Up to 500 characters, shown to the receptionist |

**Rules**
- The requester applies its own squad's cancellation rules before it sends the request (section 3, payment). Squad 9's Customer Portal allows a cancellation while the booking is pending or confirmed and today, in the branch time zone, is before `checkIn`, as PP-API-08.
- The owning Provider Portal accepts the cancellation of a booking that is `PENDING_APPROVAL` or `CONFIRMED` and whose `checkOut` date has not passed. It releases the rooms and moves no money.
- While the result of the create is unknown, Booking Relay forwards the cancellation by key. The owning Provider Portal cancels the booking if it exists, or records the cancelled key so that a late create makes no booking.
- **A cancellation that finds the booking** is a normal cancellation. The owning Provider Portal returns the booking with `status` `CANCELLED`, and that answer is final without any flag: `keyClosed` matters only when a cancellation finds no booking (part 3, section 9). If the result of the create was still unresolved, it is `CREATED`, and the cancellation is applied separately (section 7).
- **A cancellation that meets no booking on the Provider Portal leg (part 3, section 9; Team 17 D18-20).** It is final only when the owning Provider Portal answers `BOOKING_NOT_FOUND` for the same `pmsBookingId` with `error.details.keyClosed` `true`. The owner sends the flag only after it has committed the cancelled key, so no later or still-running create with that key can book. Booking Relay then answers `CANCELLED` with `booking` null and sends `BOOKING_CANCELLED` with `bookingId` null. If the result of the create was still unresolved, it also ends the create with one `CREATE_RESOLVED` with `FAILED` and `failureCode` `CANCELLED`, not `NOT_CREATED` (section 7). The requester refunds its own capture once, on the first of these messages that it reads, whatever their order (section 3, payment).
- A bare `BOOKING_NOT_FOUND` (no `keyClosed`, or `false`) is not final, like no answer and `BOOKING_IN_PROGRESS`. Booking Relay answers `OUTCOME_UNKNOWN` and keeps sending the cancellation with the same `pmsBookingId` (reconciliation, section 7). The requester shows the cancellation as pending and does not refund.
- **Squad 10's Provider Portal for M1 (`Quang6574` on PR #11, 2026-12-01; part 3, sections 9 and 14).** When a cancellation arrives before any create of the key is committed, and no create is running, it records the key as cancelled, so a later create with that key cannot book, and answers `BOOKING_NOT_FOUND`. While a create of the key is running it answers `BOOKING_IN_PROGRESS`. Whether its `BOOKING_NOT_FOUND` to a cancellation carries `keyClosed` `true` is unconfirmed for M1, so Booking Relay treats it as bare: the requester gets `OUTCOME_UNKNOWN`, the cancellation stays pending, no refund starts, and Booking Relay keeps resending it (`ncpz` on PR #11 for Squad 10's Customer Portal).
- If no attempt of the create has reached Booking Relay yet, it records the order as cancelled and answers `CANCELLED`. A create of that order read later is not forwarded and ends with `CREATE_RESOLVED` `FAILED`, `failureCode` `CANCELLED`.
- A repeated request for an order already cancelled returns the stored result.
- Every cancellation, by the customer or by the receptionist, also produces one `BOOKING_CANCELLED` outcome (section 9). The requester refunds its own capture once (K63), on whichever of the answer `CANCELLED` and this `BOOKING_CANCELLED` it reads first. The other does not refund again (section 3, payment).

**Response** `CancellationResult` on `pms.booking.cancel.response`

| Field | Type | Rule |
|---|---|---|
| `result` | CancelResult | `CANCELLED`, or `OUTCOME_UNKNOWN` when Booking Relay has no definitive answer from the owning Provider Portal after 7 seconds: the owning Provider Portal has not answered, it answered `BOOKING_IN_PROGRESS` because the create of that key is still running, or it answered a bare `BOOKING_NOT_FOUND`, without `details.keyClosed` `true` (rules above). Both codes stay on the Provider Portal leg (section 11), and the requester gets the same `OUTCOME_UNKNOWN` in all three cases. Booking Relay then reconciles the cancellation as it reconciles a create (section 7), and the final result comes as `BOOKING_CANCELLED` |
| `orderId` | string (UUID) | From the request |
| `pmsBookingId` | string | Section 3, identifiers |
| `booking` | PmsBooking or null | The booking with `status` `CANCELLED` and `cancelledBy` `CUSTOMER`; null when `result` is `OUTCOME_UNKNOWN`, or when no booking was ever created (Booking Relay never forwarded the create, or the owning Provider Portal answered `BOOKING_NOT_FOUND` with `keyClosed` `true`) |

Example payloads (the envelope is as in section 7, with `type` `CancellationRequest` and `CancellationResult` and `replyTo` `pms.booking.cancel.response`)

```json
{
  "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
  "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94",
  "bookingId": "e1c7a4d9-3b6f-4e2a-8d5c-9f0b2a6e7c31",
  "reason": "Change of travel plans"
}
```

```json
{
  "result": "CANCELLED",
  "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
  "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94",
  "booking": {
    "bookingId": "e1c7a4d9-3b6f-4e2a-8d5c-9f0b2a6e7c31",
    "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
    "status": "CANCELLED",
    "provider": { "providerId": "3d8f1a6c-9e2b-4c7d-8a5f-0b6e2d9c4a17", "name": "Sakura Hotel" },
    "branch": {
      "branchId": "7a2c5e9f-1d4b-4e8a-b6c3-9f0d2a7e5b48",
      "name": "Sakura Hotel Shinjuku",
      "address": "3-12-1 Shinjuku, Shinjuku-ku",
      "city": { "cityCode": "JP-TYO", "name": "Tokyo", "countryCode": "JP", "timeZone": "Asia/Tokyo" }
    },
    "roomId": "c9e4b2a7-6f1d-4a3c-8e5b-2d7f0a9c6e31",
    "roomName": "Standard Double Room",
    "checkIn": "2026-12-24",
    "checkOut": "2026-12-27",
    "quantity": 1,
    "adults": 2,
    "children": 0,
    "total": { "currency": "USD", "value": "360.00" },
    "discount": null,
    "cancelledBy": "CUSTOMER",
    "cancellationReason": "Change of travel plans",
    "paymentReference": null,
    "funds": { "movement": "NONE", "status": "NOT_APPLICABLE", "amount": null, "reference": null, "failureReason": null },
    "createdAt": "2026-11-30T09:05:01Z",
    "updatedAt": "2026-12-02T08:30:01Z",
    "squadCode": "SQUAD-10"
  }
}
```

Errors: `BOOKING_NOT_FOUND` (Customer Portal leg, key `orderId`), `BOOKING_ENDED` (section 11).

## 9. PMS-API-09 Booking outcome

Booking Relay tells the requester what happened to a booking: the receptionist's decision, a cancellation by either side, and the final result of every create. It publishes `BookingOutcome` on `pms.booking.outcome` on the requester's broker, key `orderId`, with the envelope `correlationId` equal to `outcomeId`. Delivery is at least once, so a requester handles a repeated `outcomeId` once (rule 8.3).

| `type` | Sent when | `status` | Other fields |
|---|---|---|---|
| `CREATE_RESOLVED` | Booking Relay knows the final result of a create (section 7) | The booking's status with `CREATED`, normally `PENDING_APPROVAL`; null with `FAILED` | `result`; `booking` with `CREATED`; `failureCode` with `FAILED` |
| `BOOKING_CONFIRMED` | The owning squad's receptionist approves the booking | `CONFIRMED` | |
| `BOOKING_CANCELLED` | The receptionist cancels, or a customer cancellation is completed (section 8) | `CANCELLED` | `cancelledBy`, `reason` |

`BookingOutcome` is the type of CP-API-04 with these differences:

| Field | Type | Rule in a PMS outcome |
|---|---|---|
| `outcomeId` | string (UUID) | Unique per outcome |
| `type` | PmsOutcomeType | **Changed:** `CREATE_RESOLVED` added, `FUNDS_UPDATED` never sent |
| `orderId` | string (UUID) | Always present |
| `pmsBookingId` | string | **Added.** Always present |
| `squadCode` | string | **Added.** The squad that owns the room |
| `bookingId` | string (UUID) or null | **Changed:** null with `FAILED`, and in the `BOOKING_CANCELLED` of a booking that was never created |
| `status` | BookingStatus or null | **Changed:** null with `FAILED` |
| `result` | CreateResult or null | **Added.** `CREATED` or `FAILED` with `CREATE_RESOLVED`; null otherwise |
| `failureCode` | string or null | **Added.** With `FAILED`: a rejection code of section 11, `NOT_CREATED` when the owner finality condition is met on a resend of the create, `DEADLINE_EXPIRED`, or `CANCELLED` when the customer's cancellation ended the create before any booking was made (section 7); null otherwise |
| `booking` | PmsBooking or null | **Added.** With `CREATED`, so that a requester that never got the create answer still has the booking; null otherwise |
| `cancelledBy` | CancelledBy or null | Set when `status` is `CANCELLED` |
| `reason` | string or null | Up to 500 characters; shown to the customer |
| `funds` | object | `movement` `NONE`, `status` `NOT_APPLICABLE`, and null `amount`, `reference` and `failureReason` (section 3, payment) |
| `inventory.releasedQuantity` | integer or null | Optional, as in CP-API-04: rooms released when the booking was cancelled |
| `occurredAt` | timestamp | When the owning Provider Portal or Booking Relay recorded the event |

What the requester does: on `CREATE_RESOLVED` with `CREATED` it records the booking, as for a `CREATED` answer; on `FAILED` and on `BOOKING_CANCELLED` it refunds its own capture (K63) if it has not refunded the order yet, whatever the order in which these outcomes and the cancellation answer arrive (section 3, payment); on `BOOKING_CONFIRMED` it marks the order confirmed and tells the customer (CP-MONEY-S01).

**A cancelled order stays cancelled, also on normal delivery (as for a replay, section 10).** Outcomes are delivered at least once, and the create answer, the cancellation answer and the outcomes come on different topics, so an older message can arrive after a newer one. If `BOOKING_CANCELLED` arrives before an older `CREATED`, in the create answer or in `CREATE_RESOLVED`, or before an older `BOOKING_CONFIRMED`, the requester keeps `CANCELLED` as the state the customer sees and records the create result separately. The older message neither reopens the order nor changes its refund (`ncpz` on PR #6, 2026-12-01).

Example: the receptionist of Sakura Hotel approves the booking.

```json
{
  "messageId": "6c2e8b4f-1a9d-4d7c-b3e5-9f0a6c2e8d14",
  "correlationId": "d7b3f9a1-4e6c-4a2b-9d8f-1c5e7b3a0f62",
  "type": "BookingOutcome",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-12-01T03:20:04Z",
  "payload": {
    "outcomeId": "d7b3f9a1-4e6c-4a2b-9d8f-1c5e7b3a0f62",
    "type": "BOOKING_CONFIRMED",
    "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
    "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94",
    "squadCode": "SQUAD-10",
    "bookingId": "e1c7a4d9-3b6f-4e2a-8d5c-9f0b2a6e7c31",
    "status": "CONFIRMED",
    "result": null,
    "failureCode": null,
    "booking": null,
    "cancelledBy": null,
    "reason": null,
    "funds": { "movement": "NONE", "status": "NOT_APPLICABLE", "amount": null, "reference": null, "failureReason": null },
    "occurredAt": "2026-12-01T03:20:00Z"
  }
}
```

Conditional example: the create above got `OUTCOME_UNKNOWN`. Seven minutes later the owning Provider Portal answers Booking Relay's resend for the `pmsBookingId` with `BOOKING_NOT_FOUND`. The payload below applies only if the owner guarantees that this key cannot create a booking afterward (section 7). The requester then refunds the 360.00 USD once. Without that guarantee, Relay keeps reconciling and sends no `CREATE_RESOLVED`; the order stays pending and no refund starts.

```json
{
  "outcomeId": "8f1a5c9e-3d7b-4e2f-b6a4-0d9c3f7e1a58",
  "type": "CREATE_RESOLVED",
  "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
  "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94",
  "squadCode": "SQUAD-10",
  "bookingId": null,
  "status": null,
  "result": "FAILED",
  "failureCode": "NOT_CREATED",
  "booking": null,
  "cancelledBy": null,
  "reason": null,
  "funds": { "movement": "NONE", "status": "NOT_APPLICABLE", "amount": null, "reference": null, "failureReason": null },
  "occurredAt": "2026-11-30T09:12:00Z"
}
```

If the customer had cancelled instead, and the owning Provider Portal had answered that cancellation with `BOOKING_NOT_FOUND` and `keyClosed` `true` while the create was still unresolved, this outcome would be the same with `failureCode` `CANCELLED` (section 7). The cancellation answer `CANCELLED` and `BOOKING_CANCELLED`, both with no booking, come with it, and the requester refunds once, on the first of the three that it reads.

## 10. What Booking Relay keeps

Booking Relay keeps one routing record per booking (PMS plan section 3). The record moves to an archive table when the booking ends (after the check-out date, or when it is rejected or cancelled) and is never deleted.

| Data | Source in this part |
|---|---|
| `pmsBookingId`, requesting `squadCode`, `orderId` | The create request and its envelope |
| Owning `squadCode`, `roomId`, `providerId`, owning squad's `bookingId` | The PMS copy and the owning Provider Portal's answer |
| Status, and the result of the create | The answers and outcomes of the owning Provider Portal |
| `total` and its currency, and the settlement status `DUE` or `NOT_DUE` | The quote and the outcomes; the settlement status becomes `DUE` on the check-in day and `NOT_DUE` when the booking is rejected or cancelled (PMS plan section 7, with Team 17's change on PR #3, 2026-11-29). No message tells the PMS that a refund was made, so Booking Relay does not wait for one; the squad that collected the payment refunds on every rejection and cancellation (section 3, payment) |
| Every `BookingOutcome` of the booking, stored before it is published. `reason` and `booking.cancellationReason` are kept null, because free text may name the customer | Section 9. Used to publish a lost outcome again (section 2) |

**Operator replay (Team 17, D18-19 on PR #6, 2026-11-30; who may ask and where, added on 2026-12-01 in PP PR #124).** A requesting squad that has lost outcomes asks Team 17, the Booking Relay operator, to publish them again. A lookup tells the person who asks whether an order exists, and a replay publishes outcomes on the requesting squad's broker, so only that squad may trigger either (`hai0w0` on PR #6, 2026-12-01). Both squads can read `pms-master`, so its issues carry no order data (`ncpz` on PR #6, 2026-12-01).

*Who may ask.* Each squad names one or two people for its own `squadCode`, each with their GitHub login and their RMIT Microsoft Teams account. A squad adds or changes its own row only by a pull request in `pms-master` that a member of that squad approves.

| `squadCode` | GitHub login | Microsoft Teams account (RMIT) |
|---|---|---|
| `SQUAD-9` | Not named yet. Team 18 adds this row | Not named yet |
| `SQUAD-10` | Not named yet. Squad 10 adds this row once its people agree to be named | Not named yet |

*How a replay runs.*
1. **Request, in public.** A listed person opens an issue in `pms-master` with only the `squadCode` and a request reference. The issue has no `orderId`, no `outcomeId` and no result. It records that a replay was asked, by whom and when. A message in the squads' shared chat is not a request.
2. **Details, in private.** In a private Microsoft Teams chat with the operator, authenticated by RMIT accounts, the same person gives the request reference and the lost `orderId`s. The operator answers there for each order.
3. **Check.** Before any lookup, any replay, or any answer about what a lookup found, the operator checks that the issue author and the Teams sender are the same person, listed for that `squadCode`. If not, the only answer is "not authorized for this `squadCode`", with no order status.
4. **Replay.** The operator runs the replay by hand. It uses each `squadCode` and `orderId` pair to find the squad's routing record, including its archive, so a requester that never received `pmsBookingId` can still ask for replay. Relay publishes any matching stored outcome to that squad's broker with its original `outcomeId`, and the operator gives that `outcomeId` in the private chat. Replay adds no status lookup topic. The requester deduplicates by `outcomeId` and preserves terminal order state, so an old outcome cannot reopen a cancelled order or start a second refund.
5. **Closing.** The operator closes the issue with a generic "handled". Nothing in the issue shows whether an order exists.

If no stored outcome matches, the operator publishes nothing and says in the private chat which case it is:
- The create has no final result yet. Booking Relay keeps reconciling it (section 7).
- Booking Relay can verify that it never received a create for that order.
- The records that Booking Relay holds cannot prove either case (`ncpz` on PR #6, 2026-11-30), for example after the PMS data is restored from a backup older than the order (`hai0w0` on PR #6, 2026-12-01).

None of these answers is a final result of the create (`ncpz` on PR #6, 2026-11-30). The requester does not refund on them, the order keeps its state, and the customer can still cancel by key (section 8, K84).

Booking Relay keeps the customer fields of a create only while it may still have to resend that create to the owning Provider Portal (section 7). It erases them once the final result of the create is known, so the routing record holds no customer personal data (PMS plan section 3).

## 11. Errors

Every error is a response with `status` `ERROR`, the `error` object of part 1, section 4.1 and a null `payload`. The codes are those of PP-API-06 to PP-API-08, so a requester handles them as it does for its own squad's rooms.

| Code | Retryable | When | Operations |
|---|---|---|---|
| `ROOM_NOT_FOUND` | false | The room is unknown, withdrawn, its provider's PMS subscription has ended (`subscriptionValidTo` read in the branch's time zone, checked when Booking Relay reads the request, section 3), its `squadCode` does not match the PMS copy, or it belongs to the requesting squad | PMS-API-06, PMS-API-07 |
| `INVALID_DATE_RANGE` | false | As PP-API-06 | PMS-API-06 |
| `INVALID_QUANTITY` | false | `quantity` out of range | PMS-API-06 |
| `NOT_ENOUGH_ROOMS` | false | Fewer free rooms than `quantity` for the stay, at the quote or when the booking arrives | PMS-API-06, PMS-API-07 |
| `QUOTE_NOT_FOUND` | false | Unknown `quoteId` | PMS-API-07 |
| `QUOTE_EXPIRED` | false | The quote expired and `payment.capturedAt` is after `expiresAt` | PMS-API-07 |
| `QUOTE_MISMATCH` | false | Room, squad, dates or quantity differ from the quote | PMS-API-07 |
| `QUANTITY_EXCEEDS_GUESTS` | false | `quantity > adults + children` | PMS-API-07 |
| `PAYMENT_NOT_COMPLETED` | false | `payment.mode` is not `PARTNER_COLLECTED` or `payment.status` is not `CAPTURED` | PMS-API-07 |
| `PAYMENT_AMOUNT_MISMATCH` | false | `payment.amount` differs from the quote `total` | PMS-API-07 |
| `BOOKING_NOT_FOUND` | false | Customer Portal leg: the requesting squad has no booking with this `orderId`. The owning Provider Portal uses the same code on the Provider Portal leg, with the key `pmsBookingId`; there it is final only with `details.keyClosed` `true` (part 3, sections 8 and 9). Booking Relay never passes that answer on to the requester (sections 7 and 8) | PMS-API-08 |
| `BOOKING_IN_PROGRESS` | true | Provider Portal leg only (Team 17 on PR #6, 2026-11-30): a cancellation by key reaches the owning Provider Portal while it is still running the create of that key. It changes nothing, and Booking Relay sends the cancellation again. The requester never receives this code: it gets `CANCELLED`, or `OUTCOME_UNKNOWN` and later `BOOKING_CANCELLED` (section 8) | None on the Customer Portal leg |
| `BOOKING_ENDED` | false | The booking's `checkOut` date has passed | PMS-API-08 |
| `BOOKING_UNAVAILABLE` | true | The owning Provider Portal has not answered a quote after 7 seconds, or the PMS cannot read its database | PMS-API-06 |

On the Provider Portal leg the owning Provider Portal answers with the codes of part 3, section 13, and Booking Relay passes `SUBSCRIPTION_INACTIVE` and `LISTING_NOT_PUBLISHED` on as `ROOM_NOT_FOUND`. A rejection that answers a resend of a create that Booking Relay already forwarded, or that Booking Relay reads after it has sent a resend of the key, ends the create only with `details.keyClosed` `true`; without the flag the requester gets `OUTCOME_UNKNOWN` and no error (section 7, a refusal to a resend).

Example of an error response: the last room went while the customer paid. The requester refunds the capture (K67), and a `CREATE_RESOLVED` outcome with `FAILED` and `failureCode` `NOT_ENOUGH_ROOMS` follows.

```json
{
  "messageId": "7a3e9c5b-1f8d-4b6a-9e2c-6d0f4b8a3e91",
  "correlationId": "2f6c8a1e-5d3b-4a9f-8e7c-1b4d6f0a9c35",
  "type": "BookingResult",
  "version": 1,
  "source": "PMS",
  "squadCode": "SQUAD-9",
  "sentAt": "2026-11-30T09:05:02Z",
  "status": "ERROR",
  "error": {
    "code": "NOT_ENOUGH_ROOMS",
    "message": "Only 0 Standard Double Rooms are free from 2026-12-24 to 2026-12-27.",
    "retryable": false,
    "details": {
      "orderId": "5d2a8f1c-7b3e-4c9d-a6f2-8e1b4c7d0a93",
      "pmsBookingId": "6f8b2d4a-9c1e-4b7f-a3d5-0e2c8a6f1b94"
    }
  },
  "payload": null
}
```

## 12. Open points for Squad 10 and for the Provider Portals part

1. Squad 10 confirms or changes the topic names, keys and creators of section 4.2, the operation IDs PMS-API-06 to PMS-API-09, and the names `PARTNER_COLLECTED`, `OUTCOME_UNKNOWN`, `CREATE_RESOLVED`, `CREATED`, `FAILED` and `pmsBookingId`.
2. Squad 10's Customer Portal follows the requester rules of sections 4.3 and 7: at most four attempts with the schedule of rule 8.3, no refund while the result is unknown, no cancellation by itself, a refund on `FAILED` and `BOOKING_CANCELLED` at most once per order (section 3), and clocks synchronised over NTP. On PR #11 (2026-12-01) Team 19 stated, as its design position and not as an approval, that its Customer Portal refunds at most once per order whatever the order in which the cancellation answer and the outcomes arrive.
3. The Provider Portals part (Team 17 for Squad 9, and Squad 10's Provider Portal team) carries the same fields to the owning Provider Portal and adds `deadlineAt`, the answer `BOOKING_NOT_FOUND` on a resend of a create it never made (Provider Portal leg, key `pmsBookingId`; the Customer Portal leg uses the same code with the key `orderId`, section 7), the cancellation by key that is recorded even before the create, and the reconciliation schedule of section 7. Team 17 agreed on 2026-11-29 that the Provider Portals part carries these fields, including `payment.capturedAt`, and keeps the name `BOOKING_NOT_FOUND`.
   Team 20 answered on 2026-11-30 that no delayed or already-running create can commit for the same key after its `BOOKING_NOT_FOUND` while its clock is within the agreed tolerance, also for a create that started before its deadline, but not when its clock is outside the tolerance. Part 3 (PR #11; Team 17 D18-20 in PP PR #127; both proposed, not merged) names the reply that carries this guarantee: `BOOKING_NOT_FOUND` with `error.details.keyClosed` `true`, for a create miss and for a cancellation that arrives before the create. Team 20 answered for M1 on 2026-12-01 (`Quang6574` on PR #11): until it stores closed keys durably, its `BOOKING_NOT_FOUND` on a create miss is bare, and `keyClosed` `true` on its answer to a cancellation that arrives before the create is unconfirmed. For M1 a `BOOKING_NOT_FOUND` from Squad 10's Provider Portal therefore stays nonterminal: a create stays `OUTCOME_UNKNOWN` (section 7), and a cancellation stays pending without a refund (section 8). Its refusal of a resend of a create is bare for M1 too, because it does not persist a separate rejection record (part 3, sections 3 and 14, point 2): the create stays `OUTCOME_UNKNOWN` (section 7, a refusal to a resend). Whether Squad 10's Provider Portal will later store closed keys and send the flag stays open (part 3, open point 2).
   Team 17 confirmed on 2026-11-30 the two time limits of section 4.3 (D18-17), the resends after a bare `BOOKING_NOT_FOUND` (section 7, D18-18) and the operator replay of section 10 (D18-19). On 2026-12-01 Team 17 added to D18-19 who may ask for a replay, the request in a `pms-master` issue without order data, and the order details in a private Microsoft Teams chat (PP PR #124). On the same day Squad 10's Provider Portal team (Team 20, `Quang6574`) confirmed the owner deadline of `sentAt` plus 30 seconds, with 5 seconds of tolerance, for its Provider Portal (section 4.3). This does not make a bare `BOOKING_NOT_FOUND` from it definitive (section 7).
4. Squad 10 states the cancellation rule that its Customer Portal applies to its customers (section 8), and the validity of its quotes (`expiresAt`), which Squad 9 sets to 15 minutes.
5. Squad 10 confirms the settlement record of section 10, or proposes another way to pay the owning squad's provider (PMS plan section 10, point 8).
6. Team 17 confirms that Booking Relay erases the customer fields of a create once the owning Provider Portal has answered it (section 10). Answered: Team 17 agreed on 2026-11-29. Booking Relay keeps the fields only while it may still have to resend the create, and erases them once the final result is known.
7. Squad 10 confirms the subscription check of section 3: Booking Relay reads `subscriptionValidTo` in the branch's time zone when it reads a quote or a create, and refuses a create read after the end even when the customer paid before it. It follows the subscription rule of part 1, section 3, which part 1's open point 6 asks Squad 10 to confirm. Team 20 agrees that Booking Relay refuses new quotes and creates from the branch-local end, even when the requester captured the payment earlier, and that "first accepted" means durably recorded by the owning Provider Portal (`ncpz` and `Quang6574` on PR #11, 2026-12-01; section 3). This is not yet Squad 10's review decision.
8. Each squad names one or two people, with their GitHub login and RMIT Microsoft Teams account, in its row of the replay list of section 10. Squad 10 adds its row once its people agree to be named (`ncpz` and `hai0w0` on PR #6, 2026-12-01).
9. Whether a booking made before the end of the subscription continues after it, and can still be viewed and cancelled (section 3, PM11). Team 20 supports this, subject to the lecturer's confirmation (`ncpz` on PR #11, 2026-12-01). The lecturer's answer is about the rooms, not about bookings already made: "only when an accommodation provider's subscription ends, their rooms are no longer accessible to all platforms joining the PMS" (thread 5, 25 November 2026). This point is separate from the subscription check of point 7, from settlement (point 5) and from the customer cancellation cutoff (point 4).
10. **For M2: which attempt a response answers.** A response on the Provider Portal leg carries the `correlationId` but not the `attempt` (part 1, section 4.1), so Booking Relay cannot attribute a refusal to one attempt once it has sent a resend. For M1 it counts every such refusal as a refusal to a resend, so a bare one ends nothing and starts no refund (section 7). Both squads decide in M2 whether a response on this leg names the attempt it answers, and how Booking Relay and the owning Provider Portals check this at run time (`ncpz` on PR #6 and Team 18 on PR #11, 2026-12-01). This does not reopen part 3 for M1.

## 13. Alternatives considered

| Point | Rejected option | Why |
|---|---|---|
| Payment | The owning squad collects the payment | The customer would pay through the other squad's gateway (PMS plan section 11, Team 18 K63) |
| Payment | A `payee` in the quote, so the requester pays the owning provider directly | The PMS carries no PayPal accounts (PM6), and Squad 9 uses escrow at Ultimo (Team 18 K47, which replaced K16) |
| Prices | Send the customer's membership so that the owning squad gives the Premium discount | The PMS carries no Premium membership (PMS plan section 3), and the owning squad cannot check a membership of another squad |
| Room hold | The quote holds the rooms until `expiresAt` | Inside Squad 9 the quote holds nothing (Team 18 K67), and a hold needs a rule against holding and abandoning rooms (thread 8) |
| Unknown result | Booking Relay sends no answer, or an `ERROR` with `retryable` true | With no answer the requester resends four times, about 54 seconds, and still does not know. A retryable error lets each resend miss the 7-second window again (K81) |
| Unknown result | The name `PENDING` | Easy to confuse with `PENDING_APPROVAL` (the booking exists and waits for the receptionist) and with a payment that is pending (K81) |
| Unknown result | A status lookup topic, `pms.booking.status.request` and `.response` | When the PMS is down nobody answers it, and when it runs it already sends the outcome (K82) |
| Unknown result | Booking Relay reports `FAILED` after 30 minutes, or the requester refunds after its fourth attempt | If the owning squad had created the booking, the customer would get both the refund and the room (K83) |
| Unknown result | The requester cancels by itself after 30 minutes or 24 hours | It may cancel a booking that the customer wants to keep, and a paid pending booking has "no automatic expiry" (thread 8, K84) |
| Deadline | One deadline counted from the first attempt | A resend could then only fetch a stored result, and a PMS stop of more than 10 seconds would fail the booking (K85) |
| Deadline | Keep the owner deadline at `sentAt` plus 10 seconds, with 2 seconds of tolerance | An owning Provider Portal that is a few seconds slow leaves the order `OUTCOME_UNKNOWN`, and Squad 10's Provider Portal asked for a looser limit (K91) |
| Deadline | One limit of 30 seconds for forwarding as well | The requester waits 10 seconds for one attempt (rule 8.3), so nobody waits for the answer to an older attempt, and the requester has already sent the next one with the same `correlationId` (K91) |
| Replay request | The `orderId`s and the results in the `pms-master` issue, or the request in the squads' shared chat | Both squads read the issue, so it would show whether another squad's order exists. A chat message does not prove that the person asking is authorized and leaves no record on GitHub (D18-19, PP PR #124) |
| Cancellation key | `bookingId`, as PP-API-08 | A booking whose result is unknown has no `bookingId` (section 8) |
| Create closed by a cancellation | End it with `failureCode` `NOT_CREATED` | `NOT_CREATED` is for the owner's answer to a resend of the create. Here the create can never commit because the customer's cancellation closed the key, the same reason as a cancellation that comes before Booking Relay forwards the create, so the code is `CANCELLED` (Team 18 on PR #11, supported by Team 19; part 3, section 9) |
| Outcome of a create | Send `CREATE_RESOLVED` only after `OUTCOME_UNKNOWN` | A requester that stopped waiting after its fourth attempt drops a late answer as an unknown `correlationId` (rule 8.3), and its order would then wait for an outcome that never comes |
| Subscription check of a create | Check `subscriptionValidTo` at `payment.capturedAt`, as the owning Provider Portal accepts a quote that expired after the capture (section 7) | `capturedAt` is written by the requester, while the subscription belongs to the owning squad's provider. PM11 judges benefits when the booking is created, and the PMS plan (section 8) refuses bookings from the end of the subscription. The customer who paid just before the end is refunded (section 3) |
| Customer data | Send the customer ID of the requesting squad | Data minimisation: Booking Relay matches a cancellation by the requesting squad and `orderId` (section 3) |

## 🔗 Liên kết kiến thức
- [[technical-documents/pms-contract/00-index|PMS Contract]]
- [[technical-documents/pms-contract/01-search-operations|PMS contract, part 1: search operations]]
- [[design-rationales/01-pms-plan|PMS Plan, sections 3, 5 and 7]]
- [[assignment-requirements/pms-requirements/01-pms-requirements|PMS Requirements]]
- [Squad 9 API contract 1.0.0 at commit 7fe521c, booking and payment (PP-API-06 to PP-API-11)](https://github.com/RMIT-Squad-9-System-Architecture/squad-9-room-scanner-api-contract/blob/7fe521c/pp-provided/02-booking-payment.md)
- [Squad 9 API contract 1.0.0 at commit 7fe521c, booking outcomes (CP-API-04)](https://github.com/RMIT-Squad-9-System-Architecture/squad-9-room-scanner-api-contract/blob/7fe521c/cp-provided/02-booking-outcomes.md)
- [Squad 9 API contract 1.0.0 at commit 7fe521c, PMS responsibilities](https://github.com/RMIT-Squad-9-System-Architecture/squad-9-room-scanner-api-contract/blob/7fe521c/pp-provided/04-cross-ecosystem-pms.md)
- [Team 18 Decisions Log, K63, K67, K81 to K85 and K91](https://github.com/RMIT-Squad-9-System-Architecture/cps-customer-portal-master/blob/main/design-rationales/01-decisions-log.md)
- [Team 17 D18-17 to D18-19 (PP PR #121)](https://github.com/RMIT-Squad-9-System-Architecture/pps-provider-portal-master/pull/121)
- [Team 17 D18-19, who may ask for a replay (PP PR #124)](https://github.com/RMIT-Squad-9-System-Architecture/pps-provider-portal-master/pull/124)
- [Team 17 D18-20, the `keyClosed` flag (PP PR #127)](https://github.com/RMIT-Squad-9-System-Architecture/pps-provider-portal-master/pull/127)
- [PMS contract, part 3: Provider Portal operations (PR #11)](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/11)
- [Team 18 order-service data model (T02)](https://github.com/RMIT-Squad-9-System-Architecture/cps-customer-portal-master/blob/main/technical-documents/sdd/09-order-service-data-model.md)
