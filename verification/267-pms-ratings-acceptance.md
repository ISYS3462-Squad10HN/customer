# PMS ratings adoption and acceptance

Related #267. Track adoption with [Customer #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98). [PMS Part 5 at `0ebe479`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/pms-contract/05-rating-operations.md) is the proposal for this rehearsal. Team 19 reviewed the proposal. Record the revision adopted for both runtimes under #98. [API #43](https://github.com/ISYS3462-Squad10HN/api-contract/pull/43) supplies offline examples. Live cases remain **Not run**. Keep the PMS transports disabled until the supported revision, principals, provider scope and request/reply schema are recorded by both sides.

## Four Customer operations

| ID | Direction and authority | Acceptance check |
| --- | --- | --- |
| PMS-API-17 | Rating Sharing requests source summaries from CP; CP answers from reviews written by its customers. | Query known rated and unrated providers. Check the requested order and each provider's Overall average, active review count and `asOf`. Exercise a failed source shard. A successful zero requires a verified read. |
| PMS-API-18 | Rating Sharing requests source review pages from CP; CP reads its own active reviews. | Verify stable creation order, provider and source scoping, archive exclusion, edits between pages and cursor expiry. Check the adopted public projection and exclude customer, booking and payment identifiers. |
| PMS-API-19 | For CP's own shared providers, Rating Sharing returns other-source rows, excluding the requesting squad. CP combines those rows with its own rounded summary. | Verify weighted half-up rounding, no requesting-squad row, unshared providers omitted from both arrays, and the distinction between missing, stale and verified-zero sources. Preserve each source's original `asOf`. |
| PMS-API-20 | CP requests partner review pages from Rating Sharing. The originating portal retains review authority. | Verify provider/source addressing, allowed public fields, ordering and continuation. Separate an empty page from an unavailable source. Expired, wrong-scope or malformed cursors cannot produce a page. |

### Verify the two summary display paths separately

- **Own shared provider, PMS-API-19.** Combine CP's rounded local 4.2 from 20 with a partner's 4.8 from 5. Expect 4.3 from 25 using decimal half-up rounding to one decimal and the oldest included `asOf`. Reject a row for the requesting squad so its reviews cannot be counted twice. In a mixed batch, verify that an unshared provider appears in neither `summaries` nor `missingSources`.
- **Missing vs. verified zero.** A partner row with null average and count 0 is a verified read. A stale (past the draft's 24-hour limit) or missing partner is listed as missing, with no fabricated zero row. Keep the local rating visible when partner data is missing. Show “No reviews yet” only when every expected source verified zero. Preserve null combined fields when every source is missing.
- **Foreign provider, PMS-API-02/03.** Display the authoritative PMS-combined result for Search and Details as returned, including nulls and `missingSources`. The result already includes the requesting squad where applicable.

### Cases for the paired run

Record expected and observed results for each case under #267, with both builds and the adopted contract revision from #98.

| Case | Expected observation under proposed Part 5 |
| --- | --- |
| Decimal tie | Combine 4.0 from 10 reviews and 4.6 from 30. The exact mean is 4.45. The displayed mean is 4.5 from 40. |
| Freshness and delayed delivery | At exactly 10 minutes the cached summary is fresh. Just after 10 minutes, request a refresh. When the source is down, its original summary is usable at exactly 24 hours and missing immediately afterwards. Deliver an older summary after a newer one and verify the newer value and its original `asOf` survive. |
| Zero and missing sources | Two verified zeros give count 0, null average and no missing sources. Two missing sources give null count, average and `asOf`. One verified zero and one missing source give count 0, null average and a partial-coverage indication. “No reviews yet” applies only to the first case. |
| Page order and continuation | Seed more than two pages with tied creation times. Expect descending creation time then descending review ID. After page one, insert a newer review, edit an older review and archive another. Continuing yields each remaining older review once in its original position. A byte-limited short page with a cursor still has a next page. |
| Cursor and retention | Reuse a cursor with the original provider and partner squad, then try another scope and the agreed expiry boundary. Confirm the requester stops serving a cached page within 60 seconds and both review-response topics have one-hour retention. Record the source cursor lifetime separately. |
| Display text | Use a synthetic comment and preset label containing literal markup and quotes, plus a preset-only review. The reader shows literal text and preserves the preset when the comment is absent. |

## Adoption checklist

- [ ] Confirm the source/requester topic pairs, service identities, ACL directions, response keys and header rules from Part 5 §§2 and 4. Test that CP cannot consume its own requests or apply a reply from the wrong source or provider.
- [ ] Confirm the public projection in §§3.5–3.7 and §6. The agreed local PP feed under #268 excludes internal review IDs and uses its own display schema. Part 5 proposes `reviewId` and `updatedAt`. Review their scope with both teams before any PMS projection uses them. Reuse active-review reads where appropriate and maintain separate DTOs for the two contracts.
- [ ] Decide the agreed timeout, resend and cursor-expiry rules. Confirm source freshness and decimal/rounding examples under §§3.3–3.4. Keep local PP statistics (#107) and its distinct-host recovery (#103) as their own test runs.
- [ ] Record the adopted spec and each deployed CP/PMS build before paired replay. Link the authorized broker configuration and the team decision under #98.

## Source-only PMS-API-17 candidate

`PmsSourceRatingAdapter` in review-service exercises the proposed Part 5 §§4–5 summary envelope on synthetic Kafka records. It is not registered as a listener, Spring bean or deployment option. It reads the local aggregate through `ProviderRatingService` only when the caller supplies authoritative CP-owned review shard routes. A verified empty read yields zero and a null average. A missing route, unreadable shard or conflicting row yields retryable `RATING_SOURCE_UNAVAILABLE`, never a successful empty result. Do not supply the local PP grant map as the PMS inventory. Part 5 permits a shared provider of either squad, and the CP needs its complete local review coverage for that provider before it can report zero.

Before wiring this adapter, agree the immutable contract, principal, topics and provider enrollment with the PMS and CP owners under #98, and agree the clock and read/produce time budget. Prove the source listener uses authenticated TLS and exact ACLs, a bounded read and publish path, and commits its offset only after a broker-acknowledged reply or a deliberate invalid-envelope discard. A read-only resend rereads CP-owned data under the original correlation and produces a new message ID. Verify that the PMS accepts only an in-scope reply on that correlation and preserves the original `asOf`. The synthetic tests do not verify the listener, broker acknowledgments or any deployed behavior.

| Remaining CP scope | Decision or evidence required |
| --- | --- |
| PMS-API-18 | Approve the independent public projection with `reviewId` and `updatedAt`; reuse active-review reads without changing the local PP DTO or granting cross-provider cursor access. Exercise edit/archive and byte-budget pagination on the actual source. |
| PMS-API-19 | Approve provider ownership addressing and the local/partner aggregate UI mapping separately from the PMS-combined foreign-provider Search result. Test fake zero, stale/missing and duplicate/replayed responses. |
| PMS-API-20 | Approve the requester path and cursor binding to provider and partner source; verify plain-text display, late/duplicate replies, restart and that other-source failure preserves local reviews. |
| Phase 3 paired run | Record both CP builds and the PMS build, effective topic ACLs/retention, four successful operations and failure/recovery evidence. Keep all new transports off until owner approval and signed Testing. |

### PMS-API-18 source responder candidate

The Reviews source adapters prepare both CP-side responders on the proposed contract. PMS-API-18 uses the existing active provider-keyset query and actual `updated_at`, with a separate proposed public DTO. Page contents exclude customer, booking, payment and feedback option identifiers; literal comment and label text stays intact. An independent PMS grant supplies complete canonical provider-to-primary routes, and the caller must explicitly approve exposing the stable review UUID and edit time for each provider. The local PP adapter, wire shape and authorization grants do not change. Approval of the proposed PMS wire UUID does not authorize exposing it in a browser response.

- No bean, Kafka listener, publisher, new topic, credentials, environment variable or deployment configuration is installed. Receiving from a differently authorized producer is never permitted solely by envelope assertions.
- PMS cursor state has its own provider-bound Redis namespace and requires its own approved TTL. A failed shard, unopened scope or corrupt/unavailable cursor store must not return an empty success. Validate the adopted source-ID scope and cursor lifetime before wiring either responder.
- Check byte-limited pages and the original provider key/correlation across resend, and use actual deployment limits at adoption. A source reply is fresh, not retained by PMS; no review payload belongs in a shared durable outbox, log, replay fixture or dead-letter topic.
- The source code does not supply the requester side or the hotel browser route. Keep both transports and broker access off until #98 records adoption, complete routes, approved record fields, isolated TLS principals and actual paired verification.

## Paired replay

Use two synthetic eligible providers with distinct owners and seed one known review per source plus an unrated source. Use the same originals when resending. Before creating or changing fixture data, record each expected value from the adopted examples. Record the request direction, sanitized provider and correlation aliases, retry counts, accepted reply count and exact builds. Run delayed, duplicate and wrong-source replies, restart while a request is outstanding, then confirm the fresh recovery response. Preserve at most one accepted result per logical request.

Reuse the [API #43 examples](https://github.com/ISYS3462-Squad10HN/api-contract/pull/43) for offline partial-summary checks. Feed the joint evidence into #81 once the partner run completes. Prepare a disable and rollback sequence with the owners and confirm readiness before any transport is activated.

## Offline replay check

Run the synthetic test cases, then run the same checker against sanitized evidence from the paired replay.

```sh
node --test verification/pms-ratings-replay.test.mjs
node verification/pms-ratings-replay.mjs path/to/sanitized-replay.json
```

Use a JSON array with one ordered timeline per leg of an original question. Each case records `operation`, `squad`, and synthetic `provider` and `correlation` aliases. Use the same alias for the same ID across the capture. Independent questions need distinct correlations. The one shared correlation is a 20 request and its relayed 18 request for the same provider at the other squad. For batched summaries use one alias for the complete ordered provider list and verify each row separately.

| Event `kind` | Record |
| --- | --- |
| `request` | `topic`, `sender` (CP or PMS), `type`, `squad`, `provider`, `correlation`, `key`, `replyTo`, and one-based `attempt`. |
| `reply` | Record the reply route fields, a synthetic `messageId` alias, `status` (OK or ERROR) and boolean `accepted`. For ERROR copy only the Part 5 §10 `errorCode` and boolean `retryable`. Omit both on OK. Use the same message alias on redelivery and a new alias for a newly produced reply. |
| `restart` | Record at its point in the timeline. Keep all sends and receives for the original request in this case. |
| `timeout` or `abandon` | Record the end of waiting, including a requester stopping early after a retryable error. A wait that leads to a resend is represented by the next request. Keep late replies in the case. |

`accepted: true` means the recipient processed that reply. A retryable error with attempts left counts as a retry signal. The next request uses the original correlation. A nonretryable error or a retryable error on the last attempt ends the question. Duplicate, late and misrouted replies have `accepted: false`. For older captures, recover the outcome and message aliases from the original evidence before running this checker.

For example, on operation 19 record request 1, a processed ERROR with `RATING_UNAVAILABLE` and `retryable: true`, request 2 on the same correlation, then a processed OK with a new message ID. The report counts one retry signal and one terminal reply. Redelivery of the first message after restart counts as ignored.

In the report, `accepted` counts terminal replies, including `terminalErrors`. Abandoned questions are counted separately. Only terminal OK on Squad 10 counts toward the four required operations. A valid failure trace can accompany a successful trace. The command exits nonzero when any success is missing or the trace violates routing, outcome, correlation or attempt rules. The source leg allows two attempts and the requester leg four.

Verify payloads, envelope version, elapsed retry deadlines, restart behavior, and broker principals and ACLs against the source records in the live run. For PMS-API-20 verify the request's `partnerSquadCode` and cross-reference the relayed PMS-API-18 case for that source using the shared correlation. The response envelope alone cannot establish which partner supplied the review page.
