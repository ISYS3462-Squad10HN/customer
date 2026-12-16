# M2 partner discovery and booking boundaries

Team 19 · Squad 10 Customer Portal · 16 December 2026 · [#79](https://github.com/ISYS3462-Squad10HN/customer/issues/79) · [#98](https://github.com/ISYS3462-Squad10HN/customer/issues/98)

Use this design with the [M2 C4 views](M2-C4-Views.md). The M1 diagrams, data models, walkthroughs and four pinned PMS files record the earlier submission. Their requester-capture and PP rating-snapshot assumptions do not apply to M2.

## Decision status

| Scope | Decision and implementation boundary |
|---|---|
| Partner search | Team 19 approved the Customer Portal scope of [PMS Part 1 at `1113f6e`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/1113f6ec6c70b1bb52266136b9e78f6dc9aebca1/technical-documents/pms-contract/01-search-operations.md). Team 17's response 86 reports agreement on addresses, branch filtering and reading past withdrawn results. These additions still need the separate Part 1 revision and joint tests. |
| Running code | The Discovery port, HTTP mapping and web views exercise the branch flow below with fixtures. Only the test application supplies a partner catalogue. A missing binding fails closed. No live partner market or payment is enabled by this change. |
| Payments | [Merged PMS booking decision](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/2da90ae1b85894d9a228fd692540a812fa710192/technical-documents/pms-contract/02-booking-operations.md#L89-L94) selects `OWNER_COLLECTED`. [Part 4 at `260aa85`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/04-payment-operations.md) remains under review. Search changes can proceed independently. |

## Discovery flow

1. Resolve the selected city against one trusted market. Japan and South Korea use local PP. Registered Vietnamese and Thai markets use PMS. Verify user-supplied city, country and code against the catalogue. Never fall back to another source. Squad 4's PP-only participation does not activate its markets. The provider's PMS subscription governs sharing. Customer Premium membership has no effect on visibility or partner pricing.
2. On PMS-API-02 the envelope identifies the requester (`SQUAD-10`). The listing's `squadCode` identifies the owner. Keep it as `sourceSquadId` and retain the original provider, branch and room UUIDs. Send city code, optional filters, match mode, page size and opaque cursor. Stay dates, party size, requested quantity and membership remain outside partner catalogue requests.
3. Default `ALL` keeps the provider-name substring and same-room rules. Explicit `ANY` searches the selected city only. PMS combines terms and filter values with OR. Branch name and formatted address join the existing provider, category, room and amenity terms. Local PP exact search remains independent.
4. Render each returned branch by ID, name and address. **An address hit includes only matching branches.** Keep the supplied order and spelling. Never retest the text, append city, guess a district or expand a hit with all branches from PMS-API-03. Give each branch its own link. A provider header can come from API-03.
5. Carry `cityCode`, `providerId` and the selected `branchId` through reload, retry and every room page. PMS-API-04 filters by branch **before** paging. Omission means all branches of the provider in this city. Reject a conflicting response as a whole. Never trim one received page or retry without the filter.
6. Keep the selected branch in browser navigation. PMS-API-05 uses `providerId`, `cityCode` and the original `roomId`. Check provider, owner, city and room, then compare the returned branch to the selection. Use the room's actual branch name and address in list and detail. No new branch filter is added to detail or quote.
7. Display base USD prices and listed quantities as `CATALOGUE`. They establish neither a room hold nor stay availability. No partner checkout action is offered. Local room lists and details without dates can also return `CATALOGUE`. Only a registered partner response carries `sourceSquadId`. Local PP checks a requested stay and returns `STAY_AVAILABILITY`.

The four common amenity filters stay unchanged. Responses can also show air conditioning, a private bathroom and accessible facilities. Configure `VITE_PMS_SQUAD_9_IMAGE_ORIGINS` with comma-separated approved HTTPS origins (scheme, host and port only) at web build time. Unconfigured or untrusted partner images show the unavailable placeholder. Never substitute fixture art for a partner room.

### Address ownership

The owner supplies one public `branch.address`. Team 17 combines house number and street with the Vietnamese ward or commune, or Thai tambon and amphoe, followed by the city. Team 20 can collect ward or district separately and compose the existing address. Squad 4 retains district or area when entered. CP stores no inferred address components and requires no separate district validation. A local PP keyword extension or a local Kafka branch filter still needs its own agreement.

### Pagination, cache and failures

PMS owns the ten-minute **ANY order** snapshot. Preserve its order across pages even if ratings change. PMS skips withdrawn listings until an eligible result or the end. A short page may continue. An empty page with a cursor is a source error. Expired `INVALID_CURSOR` offers a page-one restart with the same criteria and no old cursor. Treat a timeout, repeated cursor or mixed-branch result as failure. Never substitute an empty success.

Separate any in-flight requests and future cache entries by source and owner, city, operation, mode, filters, provider, optional branch, room, limit and cursor as applicable. Include stay fields for local availability only. Reset paging on scope changes. Without a freshness and invalidation agreement, use no persistent partner result cache. A snapshot is neither an inventory guarantee nor a rating freshness policy.

## Commerce, Trips and Reviews

Local PP keeps the existing CP capture, release, refund and reversal workflow. For new PMS orders the owner alone collects and refunds payment. CP sends no card token, charges nothing and owes no transfer. An existing order keeps the payment mode of its accepted quote.

### Partner checkout and recovery

**Design for review, checkout disabled.** Team 19 proposes these rules for [Booking Relay](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/02-booking-operations.md#L217-L378) and [payment](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/04-payment-operations.md#L43-L121) in the open PMS #16 proposal.

1. **Quote.** Commerce assigns a fresh UUID `orderId` for each new quote. Send the owner squad, room, stay, quantity, `guests.adults` (at least one), `guests.children` (zero or more) and both return URLs. Omit membership and guest identity. Require one owner payment session and link per successful quote. The owner checks availability without holding rooms. Show seller, stay, quantity, total, currency, expiry and unchanged cancellation terms. Require acceptance of each quote before sending the customer to the exact HTTPS `paymentUrl` on the owner's approved domain for that environment.
2. **Return.** Restore the signed-in customer's order. Only `successUrl` can trigger creation. `cancelUrl` neither creates nor cancels a booking. Neither return proves payment. The owner verifies payment with its gateway and checks for unused payments even without a return. Keep the accepted `orderId`, `quoteId`, stay, room, quantity and guests. The create's payment object carries only `mode` and the unchanged `paymentSessionId`. Send only `fullName`, `email`, `phone` and `countryCode` in the create’s `customer` object. Never send a customer ID or credentials through PMS. The guest name does not bind the quote.
3. **Timing.** Send the first create by `expiresAt + 3 minutes`. For timeouts or retryable errors, follow the [four-attempt limit](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/02-booking-operations.md#L155-L166). Keep the business content and `correlationId`, change `messageId` and increment `attempt`. For a create that returns `OUTCOME_UNKNOWN` or goes unanswered after four attempts, keep the order pending, block a second payment and let Relay reconcile. Silence, a bare owner lookup miss or elapsed time cannot prove failure.
4. **Booking and recovery.** The owner checks rooms again at creation. A successful create holds rooms in `PENDING_APPROVAL` until the receptionist decides. A payment made after expiry cannot secure a booking. Under the draft the owner recovers a verified unused payment in full, starting five minutes after the later of payment and quote expiry, once a late booking is ruled out. The time until the customer receives the refund varies.

### Guest data and notifications

The current [PMS create request](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/02-booking-operations.md#L322-L325) requires `fullName`, `email`, `phone` and `countryCode`. Relay forwards them as `guest` and erases its temporary copy when creation is final. Keep contact details out of quotes, outcomes, reviews, public replay requests and logs.

**Reception access.** In both owner portals below, reception uses the owning provider's account. Other providers cannot read the booking. Reception checks the name at arrival, sees the country of residence and can use email for stay issues and phone for arrival-day contact. Neither owner identifies a separate staff role needing these fields. Squad 4 automates payments and refunds without granting finance staff additional access.

| Owner | Created booking | Refused create | Contact |
|---|---|---|---|
| Squad 9 (Team 17 draft, message 92) | Keeps all four fields after checkout, cancellation or archival without automatic deletion. | Deletes email, phone and country when replying. Keeps the name for the refusal and refund record with no fixed deletion deadline. | Reception needs email for stay disruptions and phone for arrival-day issues. |
| Squad 4 (M4a and M6a) | Keeps guest details with the booking after checkout or cancellation. No automatic deletion or anonymisation. | Retains only the name for the rejection and refund record. No deletion date is specified. | Wants email on the reception booking detail screen. Arrival-day calls are possible, but there is no mandatory phone use case. |

Squad 4 would accept removing `phone` if the parties agree. Keep it required until the shared contract changes. Neither response requests a new contact relay. Team 20's owner policy and local PP guest fields need separate confirmation. These rules do not enable any additional market.

**Customer notices.** Booking Relay delivers `pms.booking.outcome` to the requesting CP. Commerce requests one confirmation email when a booking is confirmed and one real-time in-app notice on cancellation, including cancellation by reception. Deduplicate replies and replays per transition. Direct stay contact does not replace these notices.

### Replacing a quote

The proposed flow permits one pending replacement (O2) per original order (O1). Include `replacesOrderId` only for the same owner. Retain the relationship between the orders. Wait for the replacement result before acting on an old-tab return. Never create O1 once superseded. Read `details.reason` before the general error code.

| Result | Customer Portal action |
|---|---|
| `BOOKING_UNAVAILABLE` with `PREVIOUS_SESSION_NOT_CLOSED` | Keep O1 and withhold a second link. This includes an open session, processing payment, failed lookup or unknown payment state. |
| `QUOTE_MISMATCH` with `PREVIOUS_ORDER_PAID` | **Team 19 continues O1.** Stop replacement. On a valid success return, create O1 only if still in time and no create is queued or sent. Otherwise follow the existing result or owner recovery. |
| Timeout or retryable refusal of O2 | Retry the same O2 within the retry limit, including the same `orderId` and `replacesOrderId`. Do not start O3. |
| Other errors | For `INVALID_REQUEST`, correct the input before trying again. Only `INVALID_REQUEST`, `QUOTE_MISMATCH` and `BOOKING_UNAVAILABLE` apply at the owner quote step. `QUOTE_EXPIRED` and `QUOTE_SUPERSEDED` apply only at create. Stop using that quote. `PAYMENT_NOT_COMPLETED` requires confirmed non-payment. |

### Cancellation and refund display

Follow the proposed [cancellation and outcome rules](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/02-booking-operations.md#L503-L633) and [refund events](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/04-payment-operations.md#L123-L201). Keep the CP order, opaque Relay reference and owner booking ID separate.

- **Request.** Send cancellation by `orderId`, even during an unknown create. Preserve the UTC `requestedAt` recorded by the CP backend on receipt. Relay rejects a value more than five seconds ahead of its receipt time. The owner applies its policy unless Relay sets `createUnresolved` for a supporting owner. Relay omits the flag for Squad 4. CP cannot promise a refund.
- **Early cancellation.** Before a successful quote, Relay can return `BOOKING_NOT_FOUND`. From quote success it has a `pmsBookingId`. If Relay has the quote and has forwarded no create, cancellation returns `CANCELLED` and a later create fails with `CANCELLED`. For a forwarded create, an owner lookup miss without `keyClosed = true` leaves cancellation pending. If cancellation closes the key before a booking exists, the unresolved create ends as `FAILED/CANCELLED`. An existing booking keeps its creation record and is cancelled separately.
- **Trips.** A late creation or confirmation cannot reopen a cancelled order. For `CANCELLATION_REFUSED`, retain the booking and notify once across the direct reply and event. For `CANCELLATION_NOT_ALLOWED`, use `denyReason` if supplied (`PAST_CHECKIN` or `INVALID_STATUS`), otherwise show a general refusal.
- **Refund state.** Read `funds` beside `booking` in `CancellationResult`, even if the booking is null. Apply the same rules to booking outcomes and `FUNDS_UPDATED`. Show amount, currency and status for `OWNER_REFUND`. `NONE/NOT_APPLICABLE` means no refund. Use `funds.status` instead of the optional `refunded` flag. Only `SUCCEEDED` means refunded.
- **Ordering.** Deduplicate events by `outcomeId`. Keep the highest owner refund `version` per `(requestingSquadCode, orderId)` across replies and events, even when both booking IDs are null. Preserve `occurredAt`. Flag conflicting content at the same version and keep the first result. A higher version may correct `SUCCEEDED` once to terminal `FAILED`. Notify once, use `failureReason` only on failure and give a general message for `OTHER`. Do not change the booking or issue another refund.
- **Independent outcomes.** Trips can show a pending refund alongside `OUTCOME_UNKNOWN`. `FUNDS_UPDATED` changes only the refund state. For `UNUSED_PAYMENT_RECOVERED`, Relay can end an unresolved create with a separate `CREATE_RESOLVED` event (`FAILED/NOT_CREATED`, distinct `outcomeId`) only after verified full recovery and permanent key closure. A partial, failed or pending refund cannot do this.
- **Replay.** Keep `PENDING` past 24 hours without a confirmed result. After 26 hours a named representative can request [Relay replay](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/02-booking-operations.md#L704-L718). If still unresolved, give Team 17 only the owner squad code and replay request reference. Keep order data out of public requests.

### Rating ownership and proposed exchange

The CP that verifies a stay owns its customer's review and recalculates the provider summary on creation, edit or deletion. Rating Sharing distinguishes `(providerId, partnerSquadCode)` and preserves the source's `asOf`. Older data cannot overwrite newer data. For Squad 4's PP-only participation the sources are CPs 9 and 10. PP displays results without storing or calculating ratings or consuming snapshots.

| Exchange | Scope and decision status |
|---|---|
| [PP asks PMS](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/03-provider-portal-operations.md#L515-L594) | Provisional `pms.rating.request` and `pms.rating.response` exchange provider IDs and summaries only. The [PP retry budget](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/03-provider-portal-operations.md#L118-L125) applies to this leg alone. |
| PMS asks a source CP | Proposed `pms.rating.summaries.request` and `pms.rating.summaries.response` share a `correlationId`. Request 1–100 `providerIds`. Return `providerId`, `overallAverage`, `reviewCount` and `asOf` per item. Distinguish the source squad when combining results. |
| Public reviews and combined ratings | Proposed `pms.rating.reviews` relays public text, newest first, ten per page, without PMS storage. For its own shared providers a CP could request other summaries and weight by `reviewCount`. Label a local-only fallback as incomplete. Payloads still need agreement. |

A source reporting a null average and zero reviews means “No reviews yet”. Show available results and flag `missingSources`. Keep a failed request distinct from an empty result. Never count an outage as zero reviews.

**Proposal only.** Team 19 suggests refreshing summaries on demand when missing or older than ten minutes. During an outage, the proposal allows a labelled stale result for up to 24 hours with its original `asOf`. Neither limit is agreed.

#### Public review item proposed by Team 18 (M7a)

The proposed `pms.rating.reviews.response` carries the source CP's public comment, public display name and creation time. Map the independent 1 to 5 `overall` score unchanged. Map only recorded category scores to `subcategoryScores` using `SERVICE`, `FRIENDLINESS` and `ROOM`. Show available scores only. A legacy review with no category scores uses null. Never turn missing scores into zero.

`PublicReviewItem` is an isolated mapping for contract tests. The source must check visibility and supply public fields only. Exclude archived or hidden reviews, private IDs, guest contact data, preset IDs and labels. Presets and their percentages stay local because each CP has its own catalogue. No new consumer, public endpoint, storage policy or approval of the draft follows from the mapping.

### Open payment review cases

[Team 19 requested changes to PMS #16 at `260aa85`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/16#pullrequestreview-6370235730). [Team 17 accepted the cancellation and identity corrections](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/16#issuecomment-7775055232). Revised wording and joint tests remain pending. [Squad 4 distinguishes a failed lookup from confirmed absence](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/16#issuecomment-7775414666). Only the latter decision is still disputed.

| Test | Expected result for Team 19 |
|---|---|
| Restart the same owner while O1 may still be payable and its record cannot be read. Retry O2. | A failed lookup or uncertain payment blocks the link. Retry O2 unchanged. A verified closed unpaid attempt permits one replacement session. |
| A successful lookup under the authenticated requester proves that no previous attempt exists. | Squad 4 favours an ordinary quote. Team 19 requested refusal for missing records. Keep this case open until the rule is reconciled. |
| Cancel a confirmed Squad 4 stay after check-in but before checkout when the quoted policy forbids it. | Refusal with no refund. The checkout date alone cannot guarantee cancellation. |
| Submit a create with another order's payment session. | Reject the identity mismatch without creating, closing a key or refunding. Check `requestingSquadCode`, `orderId`, `quoteId` and `paymentSessionId` together. Only a correctly matched, verified payment can enter owner recovery. |

### Team 19 readiness for proposed Part 4

| Item | Status and evidence needed |
|---|---|
| Replacement orders | **Design feasibility only.** Consider a third order (O3) for O1 only after definitive refusal of O2 and only if O1 is still replaceable. Resolve a queued or sent O1 create first. If booked, wait for successful cancellation before changing the selection. |
| Return validation | **Unverified.** Build both `successUrl` and `cancelUrl` per order from the configured CP origin. Validate before quoting and test acceptance and rejection through Relay and the owner. Each must be absolute, at most 500 characters, without user information, and match the registered scheme, host and port. The two must differ when fragments are ignored. |
| CP origins | Only development `localhost` is recorded, with HTTP and any port allowed. HTTPS origins for test, demo and production are undecided. Keep owner checkout domains separate. |
| Replay | Authorised replay contacts remain undecided. |

There is no confirmed date for signed-in Commerce order retrieval in Trips, the three HTTPS registrations or joint verification of the agreed payment revision and return URLs. Verification here uses fixtures only and sets no delivery date.

## Verification and release

Run the Discovery Maven verification and web lint, coverage and build. For an isolated demo use the test-classpath `FixtureDiscoveryApplication` on loopback and set `WEB_DISCOVERY_FIXTURE_TARGET` to its origin for Vite development. Search **Da Nang**, select **Any term** and enter **Sơn Trà**. Only Beach House should remain. Load another room, open it, reload and go back. The address must remain **24 Võ Nguyên Giáp, Sơn Trà, Đà Nẵng** on both pages. Repeat with **All filters** to confirm the address alone does not match.

Before enabling a real source, pin the new Part 1 and browser revisions, verify the city list and bind the catalogue to the squad broker with SASL/SCRAM over TLS and topic permissions, then run the same checks against the partner. Include an all-withdrawn page with a later eligible item, all remaining items withdrawn, expiry after ten minutes, cross-city and mismatched branch replies, and an unavailable source. Repeat the local checks for all seven PMS response amenities, owner image URLs, UUIDs and distinct handling of cursor and validation errors with live data. Confirm the participating PPs and verify production routing separately. Disable the partner market on rollback, without redirecting it to local PP.
