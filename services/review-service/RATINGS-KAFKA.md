# Local PP ratings request/reply (#107)

Requirements: CP-RATING-U01/U02 and INT-U01–U03, parent #29. PR #211 builds on the refreshed statistics PR #210 and Customer main `553a592`, which includes [persistence #181 at merge `c177a3e`](https://github.com/ISYS3462-Squad10HN/customer/commit/c177a3ef319fa8771f55722165812079a3b3e05c). Merge #210 before #211.

The authoritative wire is AsyncAPI at `c00d75cceb22726cd63342dfa939ef5b5a34ce52`, pinned by API main `cb5fcd8`. Consume only `rs.pp.cp.rating-statistics.request` and reply only on `rs.cp.pp.rating-statistics.reply`. The request record key is its first provider ID; preserve it in success and failure replies. The key is not a shard selector. Require exactly one valid UUID `correlationId`, 16–128-character `idempotencyKey`, the pinned `replyTo`, and an offset date-time `sentAt`. Echo the original correlation spelling. Reject foreign topics, redirects, unusable record keys (null, blank or more than 64 Unicode characters), duplicate/invalid headers and malformed UTF-8 headers without a reply; expose their count through `RatingKafkaListener.rejectedRequests()` for operations integration. Do not log raw records, headers or broker/database exceptions.

The JSON body contains `providerIds`, 1–100 distinct nonblank IDs of up to 64 Unicode characters each. The idempotency-key length uses the same Unicode counting rule. Duplicate JSON keys, invalid JSON/types, duplicate IDs or a valid but mismatched record key produce a safe failure after a valid envelope. An unusable key cannot be echoed into the reply producer; count and discard it before a store read to avoid a poison record that would stop the listener on every replay. The adapter enforces a 64 KiB request resource bound; include that bound in the partner acceptance check before enabling the listener. It never interprets unknown body fields as identity, shard routes or reply destinations. Reply DTOs contain only the pinned aggregate fields, codes and labels; review texts, customer/order/review IDs, physical routes and internal denominator fields are excluded.

Example request headers:

```json
{"correlationId":"0194e08c-8a21-7bd0-8c15-1e33cb4d0007","idempotencyKey":"rating-0194e08c-8a21-7bd0","replyTo":"rs.cp.pp.rating-statistics.reply","sentAt":"2026-12-01T09:00:00Z"}
```

With key `prv-A`, request `{"providerIds":["prv-A","B"]}`. A successful empty mapped provider has `overallRating: null`, `overallRatingCount: 0`, `subcategories: []`. Any unavailable required route/shard returns the pinned error:

```json
{"status":"FAILURE","providers":[],"error":{"errorCode":"ERR_RATING_SHARD_UNAVAILABLE","message":"Could not read all requested ratings; retry the batch."}}
```

Malformed bodies with valid envelopes use `ERR_INVALID_REQUEST` and a generic message. No partial provider array is returned on failure. Each resend recalculates from committed active reviews, including edits and archives; there is no write or automatic replay of a capped cache result. An old `sentAt` is not an invented expiry rule: late requests may get a fresh correlated response. PP owns bounded retry and ignoring responses for requests it has already superseded. Correlation does not provide a global snapshot revision or exactly-once delivery.

## Runtime composition and recovery

Default startup leaves the adapter disabled. To enable it, supply `reviews.ratings.kafka.enabled=true`, a nonempty `reviews.ratings.kafka.group-id` shared by both Reviews instances, and an application-owned `ProviderRatingService` bean with the immutable trusted Reviews repository mapping described in [RATINGS.md](RATINGS.md). Missing routing fails startup. There is no fallback to the application's default database, a foreign service's store, or a client-supplied route. This repository still needs the owner-agreed production placement/pools and provisioning; do not enable using a guessed hash or fixture stores.

Use the platform owner's `spring.kafka` bootstrap and host-local credentials/trust configuration. The dedicated factories preserve these settings, require `SASL_SSL` with hostname verification, and use String/byte-array codecs without trusting Java type headers. Broker ACLs must permit only the local PP principal to produce requests, the Reviews principal to consume the configured group and produce replies, and the local PP to consume replies. A payload squad claim is not authentication. Wrong-squad denial requires an actual broker/principal test with the platform and PP owners; the topic-name test alone cannot prove it.

The consumer disables auto-commit, reads committed records and processes one record per poll. `AckMode.RECORD` with synchronous commits commits only after the listener returns. A reply send waits for broker acknowledgement, with producer `acks=all`, idempotence, two client retries, 10-second delivery/request bounds (3-second request timeout), and a 5-second maximum metadata block; the future wait is 15 seconds. A send failure is sanitized and stops the container without acknowledging that input. Restore the broker and restart the stopped container/service, or let the second instance take over. A reply accepted just before input commit failure may be delivered twice; PP must correlate/deduplicate it. Unavailable shard replies are acknowledged failures for PP to retry, rather than poison records that block the partition.

The poll interval bound is 15 minutes. Provision bounded database pools/socket timeouts and ensure the complete 100-provider read stays inside that interval; tune approved deployment budgets together rather than removing timeouts.

`/actuator/health/readiness` includes the local `ratingKafka` indicator. While the adapter is disabled it reports UP without looking up Kafka infrastructure. Once enabled, a missing, stopped, unexpected-state or paused listener reports DOWN (HTTP 503); a running listener in its expected state reports UP. Liveness stays independent. An idle group member remains ready even when there are fewer partitions than instances, so a healthy standby does not block rollout. Probe responses expose no diagnostic details. Deployment overrides of the readiness group's `include` setting must retain `ratingKafka`.

This check makes no broker RPC or shard read. A running consumer can retain local state during a broker outage, so this probe does not establish broker connectivity, reply delivery or all-shard availability. Capture functional readiness/recovery evidence under #84/#103 before deployment acceptance.

## Evidence and remaining partner acceptance

The readiness tests exercise disabled startup, missing infrastructure, stopped and paused listeners, idle group members and recovery. A local HTTP test checks readiness 503, independent liveness 200 and readiness recovery. These tests use mocked consumer state. The partner run must still demonstrate broker connectivity, reply delivery and reassignment.

The PostgreSQL suite runs the review UX edit fixture through the locked review service and then serializes the updated Kafka statistics. It covers score edits, clearing comments, retaining untouched category scores, archive and required-source failure. The persistence regressions also cover the forward migration and 13,999-character comment round trip. The current API Contract main includes the browser review-write limit in [API #33](https://github.com/ISYS3462-Squad10HN/api-contract/pull/33). The local Kafka wire revision stays pinned.

Request parsing requires one complete UTF-8 JSON document. Trailing roots, malformed bytes and tombstones are rejected before any read. Parsed valid requests that encounter unexpected internal failures return `ERR_RATING_SHARD_UNAVAILABLE`, with no private exception details, rather than blaming PP with `ERR_INVALID_REQUEST`. Shutdown interruption stops the read and listener before reply publication and retains the thread signal, leaving container recovery to the existing stop/replay path.

Startup also refuses blank consumer groups and disabled/non-HTTPS hostname checks. Consumer topic auto-creation is disabled and missing topics are fatal: the broker owner must provision the pinned topics and permissions before enabling this adapter. No automatic fallback group, new topic or partial-success wire is introduced.

Run Java 25 `mvn -pl services/review-service -am -Pengineering-format spotless:check clean verify` with the disposable PostgreSQL fixture from PERSISTENCE.md. Tests serialize the 105-review full reply (including category counts and preset percentages), reject malformed envelopes/bodies and foreign topics, inspect client security/commit settings, and simulate interrupted/failed reply delivery followed by retry. PostgreSQL cases exercise the service's actual reads, edits, archives and two-shard outage/recovery. Kafka send tests use mocked transport; no real broker or PP run is claimed.

Coordinate with Gia Bảo on [Provider #35](https://github.com/ISYS3462-Squad10HN/provider/issues/35): request the two-provider batch over the real broker, show same correlation/key, zero versus unavailable, bounded PP retry, wrong-principal denial, duplicate/late replies, broker interruption and recovery with no lost request. Record CP/PP/broker revisions, sanitized traces, independent review and staging/deployment evidence before Done. PR pushes trigger the repository's hosted CI; use the checks on the current PR head.

Local PP totals remain separate from the partial-source summaries and public-review relay proposed in [PMS Part 5](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/19) and [API #36](https://github.com/ISYS3462-Squad10HN/api-contract/pull/36). Producer acknowledgement and container error behavior follow the [Spring Kafka error-handling reference](https://docs.spring.io/spring-kafka/reference/kafka/annotation-error-handling.html).

Codex assisted with implementation and verification.
