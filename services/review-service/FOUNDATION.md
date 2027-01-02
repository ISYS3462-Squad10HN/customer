# Reviews foundation

Related #88, #100 and #101. This slice is pure Java; no endpoint, database migration, Kafka consumer, Redis adapter or scheduler is enabled.

## Source and decisions

- CP SRS v1.2 §2.6 (CP-RATING-S01–S04, M01–M03, U01–U02) and Common Requirements v1.1 (BE-M02–M08): [Canvas CP SRS](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1), [Common Requirements](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1).
- [Customer model](../../docs/design/Customer-Data-Model.md#reviews) and [M2 C4 views](../../docs/design/M2-C4-Views.md#backend-supporting-reviews), based on main ac27bac18013c4c18a25d7371c69a178a764b11a after #33 merged. The submitted M1 baseline remains unchanged.
- [M2 pinned contracts](https://github.com/ISYS3462-Squad10HN/api-contract/blob/cb5fcd8d5330337d3d803ba306354237fab3a630/M2-Contract-Baseline.md): OpenAPI, AsyncAPI and matrix at c00d75cceb22726cd63342dfa939ef5b5a34ce52 (2.0.0-draft.1).
- [Shared PMS Proposed 0.1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract), including PMS-API-16. No final partner agreement is assumed.

Review is an active provider review, not a room review. The CP order ID is separate from review ID; provider ID stays opaque. Overall is independent. Subcategories may be absent under the pinned browser schema; validation covers the complete post-edit content. Feedback codes and labels follow the pinned OpenAPI example. The domain counts up to 1,000 runs separated by Unicode White_Space. An uninterrupted string counts as one token. The pinned browser write cap stays in effect until the API #33 rollout. See [persistence and rollout](PERSISTENCE.md).

The full statistics path counts all active rows and calculates category averages only from rows with that category scored. Preset percentages use all active scores in the same category and band, with one decimal and 0.0 when that denominator is zero. A successful empty provider has a null Overall and zero count, with no subcategories. A failed read must propagate and never become an empty result. The storage caller must supply distinct active rows in one provider scope, not archives or partial shard reads.

The separate recent-average path supports 1–100 active reviews per provider using the most recent creation time and review ID as tie-breaker (proposed sampling rule). It returns only aggregates and sample counts, and does not change full PP statistics. The team clarified a maximum of 100 reviews and approximately 4–5 hour recomputation; its application to PP responses and write freshness remains open. RatingCachePolicy accepts explicit sample size, interval, refresh mode and write policy. It has no production defaults or wiring. Future Redis entries must contain aggregate averages and only necessary metadata, never individual scores, feedback or comments. Keep full PP statistics separate until #98/API #11 resolves the difference.

## Integration scaffolds

- Commerce side done (#93): the committed booking handoff is on `roomscanner.cp.commerce.booking`, described [below](#booking-topic). The Reviews consumer is opt-in for the explicit single-primary profile; deployed routing and acceptance are separate.
- SCAFFOLD [Phong / mpe1903] please implement or provide the authenticated customer identity boundary. Reviews evaluates the trusted customer against the booking owner; REST and Kafka adapter wiring and owned review reads/writes remain follow-up work. The browser must not supply trusted customer or provider identity.
- SCAFFOLD [Nam / ncpz] please implement or confirm the reviewed local PP/PMS rating mapping, sample scope and cache freshness rules (#98, #40, API #11). Do not publish proposed PMS snapshots from this foundation; the local PP statistics request and PMS snapshot are separate.
- SCAFFOLD [Khôi / khoile4058565] please implement or provide the shared headless dialog and controlled selection interfaces (#115, #116, draft #136). Hùng will wire review feedback per category, clearing or rejecting incompatible codes after a star-band change.
- SCAFFOLD [Hùng / s4045608] implement the review-side repository, transactional archive and customer index, shard routing, aggregate-only cache and request/reply adapters in their own follow-up changes. Decide archive/re-review and cancellation visibility rules with the team before enforcement.

## Commerce to Reviews handoff (internal)

[Vinh's review](https://github.com/ISYS3462-Squad10HN/customer/pull/137#issuecomment-7511168251) · [#93](https://github.com/ISYS3462-Squad10HN/customer/issues/93) · [#100](https://github.com/ISYS3462-Squad10HN/customer/issues/100).

`BookingEligibilityEvidence` is a Reviews-side representation of the committed Commerce read model, keyed by CP order ID. It carries the customer ID and opaque owning provider ID from the stored order and authoritative route, the applied positive reservation revision, reservation status, first eligible local date and authoritative property zone. Commerce owns route verification and maps PP/PMS outcomes; no Reviews consumer reads raw PP events or Commerce tables. Use the existing C4 Commerce-to-Reviews Kafka boundary for delivery once agreed. No external wire schema, topic or payment policy is changed.

- Confirmed reservation evidence is separate from payment/settlement, including a CONFIRMED + RELEASE decision whose settlement is still unknown. Cancellation requests, rejection of cancellation and unknown outcomes must not invent a committed cancellation. Commerce maps definitive rejection/accepted cancellation to their authoritative states.
- A confirmed stay with missing date, zone or current evidence is unavailable. The consumer treats an unknown zone, failed read or missing evidence as unavailable; it never falls back to stale evidence or infers a zone from a city, country or server clock. A definitive cancellation or rejection revokes eligibility even if its date is null (the pinned AsyncAPI cancellation example explicitly has a null reviewEligibleFrom). No date calculation is needed for a revoked stay.
- Reviews checks the authenticated customer and the CP order before considering the reservation. The first eligible instant is the property's local start of day. No settlement status is an input.
- Replaying identical revisions is a no-op; older revisions cannot overwrite a newer projection. Contradictory data at the same revision fails closed until newer reconciled evidence is applied. An order/customer/provider mismatch is rejected; the consumer durably quarantines the order and surfaces unavailable until a newer matching revision reconciles it. If incomplete evidence is enriched at the same revision, Commerce and Reviews must agree on a reconciliation mechanism before integration. Do not silently overwrite contradictory same-revision evidence.
- SCAFFOLD [Hùng / s4045608] implement atomic compare-and-apply by order ID and durable revision/conflict state, a current-evidence read and transaction-safe creation checks. The pure policy is not yet a repository or live consumer. Do not automatically archive an existing published review on cancellation; its visibility and re-review policy are separate decisions.

### Booking topic

Commerce writes the newest hotel revision of each booking to `roomscanner.cp.commerce.booking` at least once, after it commits that revision. The key is the CP order ID. The topic is compacted and keeps the last message of every booking. Commerce's database is the authority, so [resend first](#rebuild-reviews-from-commerce) before a rebuild.

```json
{"version":1,"orderId":"<uuid>","customerId":"<uuid>","providerId":"<uuid>","appliedRevision":2,"reservationStatus":"CONFIRMED","eligibleFrom":"2027-01-12","propertyTimeZone":"Asia/Tokyo"}
```

- The fields match `BookingEligibilityEvidence`. `reservationStatus` is one of its values except `UNKNOWN`.
- A cancellation request changes nothing until the hotel decides. Until then the message carries the state from before the request.
- `eligibleFrom` is the `reviewEligibleFrom` date the hotel sent for the booking, and Trips shows the same date. The contract defines it as the first day of the stay. If the hotel's confirmation has no date, an unreadable one, or one that differs from the check-in date, the field is missing and the stay is unavailable for review. Commerce never fills it in from the check-in date.
- A hotel's status reply has no date in the contract, so it keeps the one from an earlier message. If the earlier date is missing or does not match check-in, Commerce sends nothing for that confirmation until the hotel's own message for the same revision arrives. An invalid date from an earlier revision is not a contradiction in the newer revision. Until then the stay is unavailable for review.
- One revision never becomes eligible with two different dates. If the hotel's own confirmation repeats a revision with the known date, nothing is sent. If it has another date or none, Commerce clears the date and sends the same revision again without `eligibleFrom`. `ReviewEligibility` marks two contents for one revision as conflicting, so the stay is unavailable until a higher revision. Neither case touches the payment.
- `propertyTimeZone` comes from the rule that Commerce uses to check booking dates: Japan (`Asia/Tokyo`) and South Korea (`Asia/Seoul`) each have one zone. The hotel does not send a zone. [Hùng confirmed this limited rule on #100](https://github.com/ISYS3462-Squad10HN/customer/issues/100#issuecomment-8221837450). For any other market the field is missing, and the stay is unavailable for review.
- Expect repeats and skipped revisions, and ignore a lower revision. If Commerce crashes in the middle of a send, an older revision can land after a newer one. A running consumer ignores it, but compaction then keeps only the older one. A booking that failed before the hotel answered is never sent.
- PMS stays are not sent yet.

#### Rebuild Reviews from Commerce

Do this before any new or emptied Reviews projection reads the topic, because the topic alone can hold an older state.

1. Run [`resend-review-evidence.sql`](../commerce-service/src/main/resources/db/operations/resend-review-evidence.sql) on the Commerce database. Commerce then sends the current state of every booking again. A running consumer sees repeats and changes nothing.
2. Wait until this returns 0 on the Commerce database:

   ```sql
   SELECT count(*) FROM commerce_booking WHERE revision > evidence_revision
     AND CASE status WHEN 'CANCELLATION_REQUESTED' THEN before_cancel ELSE status END
       IN ('PENDING_APPROVAL','CONFIRMED','REJECTED','CANCELLED_BY_CUSTOMER','CANCELLED_BY_PROVIDER')
     AND NOT (CASE status WHEN 'CANCELLATION_REQUESTED' THEN before_cancel ELSE status END='CONFIRMED'
       AND review_eligible_from IS DISTINCT FROM check_in AND review_start_revision IS DISTINCT FROM revision);
   ```

3. Start the new consumer from the beginning of the topic. If Commerce crashed during step 2, start again at step 1.
4. When it starts, note the end offset of every partition. Treat every stay as unavailable for review until the consumer has stored everything up to those offsets. Finish within a day of step 1. The topic keeps every message for that long, so an older message that lands last cannot remove the newer one first.

`ReviewEvidenceDispatcherTest` runs that file after a late, older message and checks that a new consumer ends with the current confirmed and cancelled states. `PostgresReviewPersistenceTest` checks that the stored projection keeps those states when the older message arrives once more after them. The #100 consumer implements the per-partition barrier for the single-primary profile described below.

#### Consumer startup and recovery (#100)

The consumer is disabled by default. For an authorized isolated run only:

1. Use the explicit Reviews-owned primary and its applied V1–V3 schema. Enable `reviews.storage.single-primary.enabled=true` and configure its dedicated PostgreSQL URL and credentials. Do not guess a provider hash, read Commerce's database from Reviews, or point the consumer at a default/embedded database. Multiple primaries need a separately reviewed, stable order/provider-to-shard rule and completeness check.
2. Provision the pinned topic with its three partitions and 24-hour minimum compaction lag. Use the authorized Reviews principal over SASL_SSL with hostname verification; only Commerce can publish. The consumer assigns all three partitions itself and does not store Kafka group offsets. It shares no PP/PMS permissions and does not auto-create topics. Prove broker authorization with the owner before enabling.
3. Before the Commerce resend, have its operator record the complete committed end offsets and the resend start instant. Run the resend and wait for the zero-pending query above, then record the complete committed end offsets again, one per partition. Use the broker's independent topic inventory to check partitions 0, 1 and 2; reject partial or failed offset reports. Pass the UTC instant in `reviews.eligibility.kafka.resend-started-at` and the two vectors in `reviews.eligibility.kafka.resend-start-offsets` and `reviews.eligibility.kafka.resend-end-offsets` as `0:<offset>,1:<offset>,2:<offset>`, then enable `reviews.eligibility.kafka.enabled=true`. This is an operator-attested prerequisite, not a machine-verified receipt of Commerce database completeness. Without that evidence, leave the consumer and review creation unavailable.
4. The worker independently checks topic metadata, committed ends and that no log start moved past the attested interval, seeks each partition's actual beginning, and applies every record through the locked Reviews persistence transaction. Eligibility stays unavailable until each partition reaches its captured boundary after committed projection processing. A recent broker-backed catch-up is required for review creation, including the in-transaction recheck. A malformed envelope, partition change, truncated offset, database or broker error stops the worker and opens no write gate. An established order with mismatched customer/provider evidence retains its prior identity, but persists a conflicting revision until a newer matching revision reconciles it. No raw records or identifiers are logged.
5. Use a fresh resend receipt for each replay startup outside the previous receipt's replay window, or after restoring/emptying the projection or changing the topic. Catch-up must finish inside 23 hours of the resend start; a worker that has not fully caught up for 23 hours cannot resume from its prior position. Do not change topic partitions, truncate records, reset offsets or remove conflicts to force readiness. Under an outage keep eligibility unavailable, investigate with the owners, restore the authorized route/broker and repeat from the authoritative resend. The latest-pass lease bounds stale readiness during broker/worker stalls; it does not make Kafka delivery synchronous with Commerce.

`/actuator/health/reviewEligibility` reports 503 until the consumer has caught up. It is separate from load-balancer readiness so an unavailable eligibility feed does not prevent customers from reading or editing existing reviews; the creation gate itself returns unavailable. Liveness remains independent. Do not change actual deployment flags here. Verify real paired Commerce/Reviews delivery, authoritative recovery, replay gaps, cancellation and ACL denial under #93/#100/#229 before requesting activation.

The focused tests use synthetic records and a mocked broker, and the optional PostgreSQL regression reconstructs the repository after an identity mismatch. Neither establishes deployed, partner or signed Testing acceptance. Codex assisted with implementation and verification.

Commerce sends with `COMMERCE_REVIEW_EVIDENCE_ENABLED=true`, after `infra/data/kafka.sh` and the migration `V20__review_evidence.sql`. The first run also sends the earlier bookings that a hotel answered. Commerce did not store the hotel's date before `V20`, so it does not send bookings confirmed before then. They stay unavailable for review until the hotel sends its confirmation again or a newer decision with a date. It is off by default, and production does not pass it yet.

Shared synthetic fixture (eligible date 2027-01-12, Asia/Tokyo): confirmation revision 2, 2027-01-11T14:59:59.999999999Z is too early and 15:00:00Z is eligible; duplicate revision 2 is a no-op; cancellation revision 3 revokes eligibility; replaying confirmation revision 2 leaves revision 3 revoked. See `ReviewEligibilityFoundationTest`. This fixture can be reused by Commerce without importing Reviews source.

## Persistence and adapter review acceptance

- [Vinh's follow-up review](https://github.com/ISYS3462-Squad10HN/customer/pull/137#pullrequestreview-6242401103): #100 must re-read and validate the current eligibility revision within the review creation transaction, serialized against projection updates for the same CP order. Place the projection row and review write in the same provider-shard transaction (or agree an equivalent atomic protocol before implementation). An earlier read alone cannot authorize the insert. Enforce a database uniqueness constraint for active reviews per order; translate a duplicate into a conflict. Do not assume application-level checks alone prevent concurrent inserts.
- Add a deterministic database integration test with two transactions and a latch/barrier: pause creation after its initial read of confirmed revision N; commit cancellation N+1 to the Reviews projection; release creation and assert it cannot commit an active review using N. Also race two valid submissions for the same order and assert exactly one active review commits. Use bounded waits and verify the actual persisted rows; no timing-only sleeps or in-memory substitutes for transaction evidence. A review committed before cancellation is a separate visibility policy. These tests belong in the #100 persistence slice, which is not implemented by this foundation.
- [Nam's review](https://github.com/ISYS3462-Squad10HN/customer/pull/137#pullrequestreview-6257443270): reuse the 105-active-review scenario from `RatingCalculatorFoundationTest` when implementing #107's local PP adapter. The oldest five rows have Overall/Service/Friendliness/Room = 1 and SERVICE_SLOW; the latest 100 have Overall 5, Service 4, no Friendliness and Room 3; 50 select SERVICE_CONVENIENT. The full PP reply must retain Overall count 105 and average 4.8, Service 105/3.9, Friendliness 5/1.0, Room 105/2.9, SERVICE_SLOW 5/5 (100.0%) and SERVICE_CONVENIENT 50/100 (50.0%). Capped display averages use only the latest 100 (Overall 5.0, Service 4.0, no Friendliness score, Room 3.0). Assert the serialized reply, including correlation and all preset counts/percentages, against the pinned schema when the adapter exists. No capped cache value may supply that full reply. The current calculator fixture does not establish Kafka/adapter behavior.

## Foundation tests

All new test classes end in FoundationTest and have a FOUNDATION TEST marker. They use synthetic values and have no external dependencies. They are easy to locate and may be replaced when feature tests mature, provided equivalent boundary coverage remains.

Run from the root with Java 25: `mvn -pl services/review-service -am verify`. To run just the new tests: `mvn -pl services/review-service -am test -Dtest='*FoundationTest' -Dsurefire.failIfNoSpecifiedTests=false`. The existing coverage gate is unchanged.

These cases cover independent scores, range and band validation, catalogue groups, duplicates, stale feedback on edit, text limits, immutable review identity, full versus capped statistics, percentages, successful empty reads, failed-read propagation and policy construction. The eligibility fixture additionally covers ownership, missing evidence, Tokyo midnight, duplicate and stale revisions, conflicting revisions and definitive cancellation. These are pure policy tests; live authentication, eligibility persistence, transactional archive, actual shard reads, cache refresh, Kafka and staging behavior remain unverified.
