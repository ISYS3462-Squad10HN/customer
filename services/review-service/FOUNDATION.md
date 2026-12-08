# Reviews foundation

Related #88, #100 and #101. This slice is pure Java; no endpoint, database migration, Kafka consumer, Redis adapter or scheduler is enabled.

## Source and decisions

- CP SRS v1.2 §2.6 (CP-RATING-S01–S04, M01–M03, U01–U02) and Common Requirements v1.1 (BE-M02–M08): [Canvas CP SRS](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1), [Common Requirements](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1).
- [Customer model](../../docs/design/Customer-Data-Model.md#reviews) and [C4 views](../../docs/design/C4-Views.md), main baseline c85bf782e95f8343e53e2c2d926c9501dc2d10e3; bootstrap #33 at 7c74952078ab3e2b049026b2a0fd190db77b55b3.
- [M2 pinned contracts](https://github.com/ISYS3462-Squad10HN/api-contract/blob/cb5fcd8d5330337d3d803ba306354237fab3a630/M2-Contract-Baseline.md): OpenAPI, AsyncAPI and matrix at c00d75cceb22726cd63342dfa939ef5b5a34ce52 (2.0.0-draft.1).
- [Shared PMS Proposed 0.1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract), including PMS-API-16. No final partner agreement is assumed.

Review is an active provider review, not a room review. The CP order ID is separate from review ID; provider ID stays opaque. Overall is independent. Subcategories may be absent under the pinned browser schema; validation covers the complete post-edit content. Feedback codes and labels follow the pinned OpenAPI example. The 1,000-word check counts whitespace-delimited tokens (Unicode whitespace); the 10,000-character check counts Unicode code points.

The full statistics path counts all active rows and calculates category averages only from rows with that category scored. Preset percentages use all active scores in the same category and band, with one decimal and 0.0 when that denominator is zero. A successful empty provider has a null Overall and zero count, with no subcategories. A failed read must propagate and never become an empty result. The storage caller must supply distinct active rows in one provider scope, not archives or partial shard reads.

The separate recent-average path supports 1–100 active reviews per provider using the most recent creation time and review ID as tie-breaker (proposed sampling rule). It returns only aggregates and sample counts, and does not change full PP statistics. The team clarified a maximum of 100 reviews and approximately 4–5 hour recomputation; its application to PP responses and write freshness remains open. RatingCachePolicy accepts explicit sample size, interval, refresh mode and write policy. It has no production defaults or wiring. Future Redis entries must contain aggregate averages and only necessary metadata, never individual scores, feedback or comments. Keep full PP statistics separate until #98/API #11 resolves the difference.

## Integration scaffolds

- SCAFFOLD [Vinh / Vinhle1710] please implement the committed Commerce booking read-model handoff (#93), using the proposed fields and fixture below. Publish only after the authoritative order revision is applied; use the stored order and verified owner route for identity.
- SCAFFOLD [Phong / mpe1903] please implement or provide the authenticated customer identity boundary. Reviews evaluates the trusted customer against the booking owner; REST and Kafka adapter wiring and owned review reads/writes remain follow-up work. The browser must not supply trusted customer or provider identity.
- SCAFFOLD [Nam / ncpz] please implement or confirm the reviewed local PP/PMS rating mapping, sample scope and cache freshness rules (#98, #40, API #11). Do not publish proposed PMS snapshots from this foundation; the local PP statistics request and PMS snapshot are separate.
- SCAFFOLD [Khôi / khoile4058565] please implement or provide the shared headless dialog and controlled selection interfaces (#115, #116, draft #136). Hùng will wire review feedback per category, clearing or rejecting incompatible codes after a star-band change.
- SCAFFOLD [Hùng / s4045608] implement the review-side repository, transactional archive and customer index, shard routing, aggregate-only cache and request/reply adapters in their own follow-up changes. Decide archive/re-review and cancellation visibility rules with the team before enforcement.

## Commerce to Reviews handoff (internal proposal)

[Vinh's review](https://github.com/ISYS3462-Squad10HN/customer/pull/137#issuecomment-7511168251) · [#93](https://github.com/ISYS3462-Squad10HN/customer/issues/93) · [#100](https://github.com/ISYS3462-Squad10HN/customer/issues/100).

`BookingEligibilityEvidence` is a Reviews-side representation of the committed Commerce read model, keyed by CP order ID. It carries the customer ID and opaque owning provider ID from the stored order and authoritative route, the applied positive reservation revision, reservation status, first eligible local date and authoritative property zone. Commerce owns route verification and maps PP/PMS outcomes; no Reviews consumer reads raw PP events or Commerce tables. Use the existing C4 Commerce-to-Reviews Kafka boundary for delivery once agreed. No external wire schema, topic or payment policy is changed.

- Confirmed reservation evidence is separate from payment/settlement, including a CONFIRMED + RELEASE decision whose settlement is still unknown. Cancellation requests, rejection of cancellation and unknown outcomes must not invent a committed cancellation. Commerce maps definitive rejection/accepted cancellation to their authoritative states.
- A confirmed stay with missing date, zone or current evidence is unavailable. The future adapter must reject invalid or unknown zone IDs, treat failed/missing reads as unavailable, and not fall back to stale evidence or infer a zone from a city, country or server clock. A definitive cancellation or rejection revokes eligibility even if its date is null (the pinned AsyncAPI cancellation example explicitly has a null reviewEligibleFrom). No date calculation is needed for a revoked stay.
- Reviews checks the authenticated customer and the CP order before considering the reservation. The first eligible instant is the property's local start of day. No settlement status is an input.
- Replaying identical revisions is a no-op; older revisions cannot overwrite a newer projection. Contradictory data at the same revision fails closed until newer reconciled evidence is applied. An order/customer/provider mismatch is rejected; the future consumer must quarantine and surface unavailable if that order cannot be safely reconciled. If incomplete evidence is enriched at the same revision, Commerce and Reviews must agree on a reconciliation mechanism before integration. Do not silently overwrite contradictory same-revision evidence.
- SCAFFOLD [Hùng / s4045608] implement atomic compare-and-apply by order ID and durable revision/conflict state, a current-evidence read and transaction-safe creation checks. The pure policy is not yet a repository or live consumer. Do not automatically archive an existing published review on cancellation; its visibility and re-review policy are separate decisions.

Shared synthetic fixture (eligible date 2027-01-12, Asia/Tokyo): confirmation revision 2, 2027-01-11T14:59:59.999999999Z is too early and 15:00:00Z is eligible; duplicate revision 2 is a no-op; cancellation revision 3 revokes eligibility; replaying confirmation revision 2 leaves revision 3 revoked. See `ReviewEligibilityFoundationTest`. This fixture can be reused by Commerce without importing Reviews source.

## Foundation tests

All new test classes end in FoundationTest and have a FOUNDATION TEST marker. They use synthetic values and have no external dependencies. They are easy to locate and may be replaced when feature tests mature, provided equivalent boundary coverage remains.

Run from the root with Java 21: `mvn -pl services/review-service -am verify`. To run just the new tests: `mvn -pl services/review-service -am test -Dtest='*FoundationTest' -Dsurefire.failIfNoSpecifiedTests=false`. The existing coverage gate is unchanged.

These cases cover independent scores, range and band validation, catalogue groups, duplicates, stale feedback on edit, text limits, immutable review identity, full versus capped statistics, percentages, successful empty reads, failed-read propagation and policy construction. The eligibility fixture additionally covers ownership, missing evidence, Tokyo midnight, duplicate and stale revisions, conflicting revisions and definitive cancellation. These are pure policy tests; live authentication, eligibility persistence, transactional archive, actual shard reads, cache refresh, Kafka and staging behavior remain unverified.
