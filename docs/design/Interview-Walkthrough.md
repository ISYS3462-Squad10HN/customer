# Milestone 1 interview walkthrough

Open the [design evidence index](M1-Design-Evidence.md), [design report](Design-Report.md#5-quality-rationale-and-trade-offs), [C4 views](C4-Views.md), [data model](Customer-Data-Model.md) and [wireframes](UX-Wireframes.md) before the interview. Start each trace from the screen or actor, follow the service and data record, then show the customer or partner outcome. The examples below are design walkthroughs. Identify any evidence presented as a live integration or a contract-compatible mock by its revision and result.

## Representative traces

| Journey and requirements | What to show in the interview |
|---|---|
| **Login, recovery and profile** · CP-LOGIN-S01, M01–M04, U02–U04 and U06 · CP-PROFILE-U01–U02 | Follow UI → hook → service → gateway → Identity → account shard. Show the indexed directory on a route-cache miss, controlled unavailability on a login outage and a JP-to-KR profile move. Recheck both login identifiers and the saved profile. [Identity model](Customer-Data-Model.md#account-shard-key) · [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19), [#21](https://github.com/ISYS3462-Squad10HN/customer/issues/21) |
| **Search and room details** · CP-SEARCH-S01–S03 and M02–M03 · FE-U01–U02 | Use a Tokyo search to trace Room Discovery → headless paging → gateway → Discovery → local PP. Show lazy loading and a stale reply discarded after a filter change. [Room Discovery view](C4-Views.md#frontend-1-room-discovery-business-component) · [#22](https://github.com/ISYS3462-Squad10HN/customer/issues/22) |
| **Booking, cancellation and refund** · CP-BOOK-S01–S02 · CP-MONEY-S01, M01–M03 and U01–U03 · PP-DISCOUNT-S01–S02 | Show the accepted authoritative quote, Commerce saving the order and claiming the payment attempt, verified sandbox capture, then the Kafka booking request. Recover a lost reply by CP order ID. PP decides cancellation and authorises refund. CP displays reservation and refund states separately. [Commerce view](C4-Views.md#backend-1-commerce-service) · [Payment flows](Payment-and-Refund-Flows.md) · [#27](https://github.com/ISYS3462-Squad10HN/customer/issues/27), [#28](https://github.com/ISYS3462-Squad10HN/customer/issues/28) |
| **Review and on-demand statistics** · CP-RATING-S01–S04, M01–M03 and U01–U02 · PP-RATING-U01–U02 | Trace PP stay eligibility to a provider-sharded review. Show a pre-stay rejection, then edit or archive an eligible review. The next PP Kafka request carries the same correlation ID in its response and visits the relevant shards. Treat an unavailable shard as an error. [Reviews model](Customer-Data-Model.md#reviews) · [#26](https://github.com/ISYS3462-Squad10HN/customer/issues/26), [#29](https://github.com/ISYS3462-Squad10HN/customer/issues/29) |
| **Premium event suggestions** · CP-SUB-S01–S02 · CP-EVENT-S01, M01–M03 and U01–U02 · PP-EVENT-U01 | Trace confirmed payment → entitlement → event favourite → PP’s Kafka suggestions → CP inbox. Show the event-city search link and suppress a late reply after expiry or unfavouriting. [Engagement view](C4-Views.md#backend-2-regional-engagement-service) · [#30](https://github.com/ISYS3462-Squad10HN/customer/issues/30) |
| **Cross-squad city search and checkout** · CP SRS §§1 and 3 · PP SRS §2.9 · BE-U09 and DEP-U05 | Compare Tokyo via local PP with Hanoi via PMS (Machine 5). Open the Hanoi fixture’s room link in a fresh session. The city code selects the owner, and the link carries the original IDs. Verify the live stay and owner quote before payment. Run the same Hanoi search as a completed empty `200` (**No rooms found**) and as a timeout `503` (**Retry**, same search and source). The same RoomScanner UI serves both routes. [Redrawn wireframes](UX-Wireframes.md#cross-squad-city-search) · [Hanoi fixture](https://github.com/ISYS3462-Squad10HN/api-contract/blob/b2c5f78eae9412f4d8f2db5bd254612afaf5f30b/API%20contracts/search-routing-acceptance.md) · [#40](https://github.com/ISYS3462-Squad10HN/customer/issues/40) |

Use the [proposed M1 flow confirmed for rehearsal](https://github.com/ISYS3462-Squad10HN/customer/pull/52#issuecomment-7256342184). Each market has one route: local PP for Japan and South Korea or PMS for Vietnam and Thailand. Keep cross-squad sign-off pending in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31), and label any fixture or mock shown during the walkthrough.

## Selected bonus cases

| Bonus | Design case to show |
|---|---|
| **Escrow** · CP-MONEY-U04 and PP-MONEY-U01 | Follow a verified capture held on the booking-side Stripe platform, PP-authorised transfer, then a cancellation with a refund and eligible transfer reversal. The selected escrow path replaces the Medium direct-payment and separate return-payout flow in Provider Portal SRS §2.6.3. A bank payout is a separate operation where supported. [Sandbox cases](Payment-and-Refund-Flows.md#sandbox-acceptance-cases) |
| **Two-month favourite notification** · CP-EVENT-U03 and PP-EVENT-U02 | Use the published example's 12 April 2027 start and 11 February 2027 cutoff. Show an earlier favourite waiting until 11 February, a favourite after the cutoff receiving suggestions promptly, and an ongoing event. A description edit preserves the schedule. [Timing decision](CP-PP-Integration-Decisions.md#kafka-and-event-delivery) |
| **Full-text search** · CP-SEARCH-M01 and PP-SEARCH-M01 | Discuss this optional SRS case separately from the proposed exact-search path. Explain the bonus OR behaviour only with an agreed fixture. The launch walkthrough uses the exact matching rules in [API contract PR #8](https://github.com/ISYS3462-Squad10HN/api-contract/pull/8). [Search decision](CP-PP-Integration-Decisions.md#search-and-freshness) |

## Defend the design and data model

For each quality, state the **two advantages and two limitations** in the [report's quality table](Design-Report.md#5-quality-rationale-and-trade-offs). Point to a design decision or stored record and explain what you would measure or demonstrate. For example, a review request for one provider should visit its indexed shard, while a request for a heavily reviewed provider can still concentrate load on that shard.

For the data model, explain the difference between a local foreign key and an opaque partner identifier. Show `ACCOUNT_ROUTE` and `LOGIN_IDENTIFIER` for shard routing, the CP order and optional PP reservation for lost replies, and the active review and archive for eligibility and statistics. [Customer Portal data model](Customer-Data-Model.md) · [Squad integration model](Squad-Data-Model.md)

## Rehearsal and feedback record

Use the 3 December rehearsal date proposed in [#11](https://github.com/ISYS3462-Squad10HN/customer/issues/11) when confirmed. Each member should practise one trace and one design decision tied to their own GitHub contribution. Khôi's listed action is to rehearse the feature traces. Start with the [responsive UX walkthrough](UX-Wireframes.md#acceptance-walkthrough), then trace a changed quote or lost booking reply through Commerce, the payment attempt and the PP reservation. Finish with the customer-visible outcome and the open interface assumptions in [#1](https://github.com/ISYS3462-Squad10HN/customer/issues/1).

Record the actual session time, revision, participants, trace rehearsed, feedback and resulting correction in [#11](https://github.com/ISYS3462-Squad10HN/customer/issues/11). The approved design, a mock walkthrough and a live integration result each have their own evidence.

### Khôi's rehearsal sequence

Use [the responsive checkout and Trips changes](https://github.com/ISYS3462-Squad10HN/customer/pull/47) to show your contribution. Then use [the Hanoi wireframes and interview changes](https://github.com/ISYS3462-Squad10HN/customer/pull/52) to connect the UI to the architecture. The examples below are expected results for a design rehearsal.

| Prompt | Expected walkthrough result |
|---|---|
| **A quote changes before payment.** Open the [desktop and mobile walkthrough](UX-Wireframes.md#acceptance-walkthrough). | Show the previous and revised totals in the quote currency. Declining stops checkout. Accepting returns to checkout and the customer uses the separate pay action. The typed browser quote is tracked in [#1](https://github.com/ISYS3462-Squad10HN/customer/issues/1). |
| **The booking reply is lost after verified capture.** Follow the [Commerce view](C4-Views.md#backend-1-commerce-service) and [order and payment model](Customer-Data-Model.md#commerce). | Trace the saved CP order through the payment attempt and the correlated booking request. Keep the same order ID while checking the outcome. Trips shows a status check until PP confirms a reservation or a terminal outcome. A terminal rejection and the customer's refund appear separately. Quote and pre-booking-ID status lookup are [M1 mocks for the local PP route](https://github.com/ISYS3462-Squad10HN/api-contract/pull/6#issuecomment-7305072262). |
| **Compare Tokyo and Hanoi search.** Open the [Tokyo exact-search mock](https://github.com/ISYS3462-Squad10HN/api-contract/blob/a52b566931ed8c3b4a68f2978ba0851fddebc8e8/API%20contracts/search-routing-acceptance.md#m1-only-mock-exact-local-kafka-search) and the [Hanoi screens](UX-Wireframes.md#cross-squad-city-search). | In the Tokyo mock, the selected room types are alternatives and Wi-Fi plus kitchen must be on the same qualifying room. In the Hanoi design, resolve a fresh link using the city and original owner IDs. Show the completed empty state and the retry state separately. Treat catalogue prices and counts as indicative. Ask the owning Provider Portal to confirm stay availability and quote the price, then get the customer's acceptance before payment. |
| **The Hanoi booking result is unknown after payment.** Follow the [Customer Portal booking and recovery design](https://github.com/ISYS3462-Squad10HN/api-contract/pull/9). | Keep the order pending and reconcile using the same booking reference. A timeout or an unconfirmed missing booking keeps the order pending. Refund the original charge at most once, after an authoritative failure or a confirmed cancellation that authorises a refund. A late create reply leaves a cancelled order closed. The shared PMS agreement is tracked in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31). |

Use the [report's quality table](Design-Report.md#5-quality-rationale-and-trade-offs) to explain the trade-off behind the first two prompts. For example, the Commerce outbox and deduplication protect the order on replay. A second service instance still depends on the order store being recoverable.

| Participant | Contribution and trace shown | Feedback or correction | Evidence link |
|---|---|---|---|
| Nam | | | |
| Vinh | | | |
| Phong | | | |
| Khôi | | | |
| Hùng | | | |
