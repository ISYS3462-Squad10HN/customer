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

- SCAFFOLD [Vinh / Vinhle1710] please implement or provide the Commerce booking-outcome projection contract: CP order/customer/provider IDs, authoritative first-day date and time zone, revision, cancellation/revocation and availability semantics. Hùng will implement the review-side eligibility projection and persistence (#100). No fake eligibility or default time zone.
- SCAFFOLD [Phong / mpe1903] please implement or provide the authenticated customer identity boundary. Hùng will use it to enforce owned review reads/writes; the browser must not supply trusted customer or provider identity.
- SCAFFOLD [Nam / ncpz] please implement or confirm the reviewed local PP/PMS rating mapping, sample scope and cache freshness rules (#98, #40, API #11). Do not publish proposed PMS snapshots from this foundation; the local PP statistics request and PMS snapshot are separate.
- SCAFFOLD [Khôi / khoile4058565] please implement or provide the shared headless dialog and controlled selection interfaces (#115, #116, draft #136). Hùng will wire review feedback per category, clearing or rejecting incompatible codes after a star-band change.
- SCAFFOLD [Hùng / s4045608] implement the review-side repository, transactional archive and customer index, shard routing, aggregate-only cache and request/reply adapters in their own follow-up changes. Decide archive/re-review and cancellation visibility rules with the team before enforcement.

## Foundation tests

All new test classes end in FoundationTest and have a FOUNDATION TEST marker. They use synthetic values and have no external dependencies. They are easy to locate and may be replaced when feature tests mature, provided equivalent boundary coverage remains.

Run from the root with Java 21: `mvn -pl services/review-service -am verify`. To run just the new tests: `mvn -pl services/review-service -am test -Dtest='*FoundationTest' -Dsurefire.failIfNoSpecifiedTests=false`. The existing coverage gate is unchanged.

These cases cover independent scores, range and band validation, catalogue groups, duplicates, stale feedback on edit, text limits, immutable review identity, full versus capped statistics, percentages, successful empty reads, failed-read propagation and policy construction. Tests do not establish ownership, eligibility, transactional archive, actual shard reads, cache refresh, Kafka or staging behavior.
