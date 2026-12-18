# Local Provider rating statistics (#101)

Requirements: CP-RATING-M03 and CP-RATING-U02, parent #29. PR #210 builds on Customer main `553a592`, including [persistence #181 at merge `c177a3e`](https://github.com/ISYS3462-Squad10HN/customer/commit/c177a3ef319fa8771f55722165812079a3b3e05c) and review UX #204. Review the statistics diff against main before merging Kafka PR #211.

`ProviderRatingService` accepts an immutable server-owned mapping from each opaque provider ID to its required Reviews primary repositories. Composition must supply only Reviews stores, preserve owner-issued IDs, and use the same authoritative placement as review writes. Unknown providers/routes return unavailable. Never choose a shard from a Kafka partition key, browser input, an arbitrary caller URL, or another service's database. Confirm placement changes with #100/#98 before rollout; replicas are alternatives for failover, not additional shards to sum.

The service resolves the entire batch before reading. It preserves request order, accepts 1–100 distinct nonblank IDs, and visits only the required repositories. A failed read, foreign-provider row or duplicate review identity fails the whole batch. No partial result escapes as success. Successful empty providers have null Overall, zero count and no subcategories. Repeated lookups read active rows afresh, reflecting edits and archives; the capped recent-average/cache policy never supplies full PP statistics.

Counts and category denominators follow `RatingCalculator`: missing category scores do not count toward that category; preset percentages use active reviews scored in the same category and star band, rounded to one decimal. There is no cross-shard atomic snapshot promise. Each provider read uses the repository's database transaction; cross-shard reads are performed sequentially. Runtime pools must have bounded connection and socket timeouts in addition to the existing JDBC lock/statement deadlines.

No new public HTTP endpoint, shared PMS publisher or UI is introduced. Existing #88 UI acknowledgements still invalidate related views; this full-statistics path reads committed data instead of trusting client invalidation. API main `cb5fcd8` pins wire `c00d75c`; local Kafka topics are `rs.pp.cp.rating-statistics.request` and `rs.cp.pp.rating-statistics.reply`. The PMS messages 31/32 proposal describes a separate summaries/public-review contract. Their partial-source and freshness rules do not alter local PP whole-batch failure semantics.

## Verification and integration

Review persistence and statistics use committed Reviews rows. The PostgreSQL tests cover the forward migration, a 13,999-character comment round trip, locked edit and archive behavior, and interrupted index delivery. Delayed index acknowledgement cannot replace provider statistics. The current API Contract main contains the browser review-write limit from [API #33](https://github.com/ISYS3462-Squad10HN/api-contract/pull/33). The local PP AsyncAPI wire stays pinned at `c00d75c`. [PMS Part 5](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/19) proposes a separate cross-squad exchange.

Provider batches are copied before reading so caller mutation cannot change the validated scope. Missing or empty routing, null route entries and failed reads return unavailable. An interrupted request stops before reading additional shards and preserves the interruption signal.

Use Java 25 and `mvn -pl services/review-service -am -Pengineering-format spotless:check clean verify` with the disposable `REVIEW_TEST_JDBC_*` fixture described in PERSISTENCE.md. Unit cases cover routing, unused stores, malformed batches, immutable configuration, missing routes, duplicate/foreign rows and sanitized failures. The PostgreSQL suite exercises two independently migrated shard schemas, required-source outage/recovery, and the 105-review full-statistics fixture through the new service, including edits and archives. These schemas share one local PostgreSQL process; they do not demonstrate separate deployed hosts or replica failover.

Supply the trusted mapping at application composition before enabling #107. Authenticate the local PP through dedicated broker principals/topic ACLs; provider IDs do not establish entitlement. Record exact CP/PP revisions, actual Kafka correlation/retry evidence, independent review, staging and deployment before Done. Local synthetic PostgreSQL evidence is not a live partner test. #103 owns deployed redundant-instance proof.

Codex assisted with implementation and verification.
