# PMS ratings adoption and acceptance

Related #267. Track adoption with [Customer #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98). [PMS Part 5 at `0ebe479`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/pms-contract/05-rating-operations.md) is the proposal for this rehearsal. Team 19 reviewed the proposal. Record the revision adopted for both runtimes under #98. [API #43](https://github.com/ISYS3462-Squad10HN/api-contract/pull/43) supplies offline examples. Live cases remain **Not run**. Keep the PMS transports disabled until the supported revision, principals, provider scope and request/reply schema are recorded by both sides.

## Four Customer operations

| ID | Direction and authority | Acceptance check |
| --- | --- | --- |
| PMS-API-17 | Rating Sharing requests source summaries from CP; CP answers from reviews written by its customers. | Query known rated and unrated providers. Check the requested order and each provider's Overall average, active review count and `asOf`. Exercise a failed source shard. A successful zero requires a verified read. |
| PMS-API-18 | Rating Sharing requests source review pages from CP; CP reads its own active reviews. | Verify stable creation order, provider and source scoping, archive exclusion, edits between pages and cursor expiry. Check the adopted public projection and exclude customer, booking and payment identifiers. |
| PMS-API-19 | CP asks Rating Sharing for partner summaries. Rating Sharing owns the returned aggregate. | Compare all sources available, verified zero, one missing source, a stale source and all sources missing. Preserve the original `asOf`, `missingSources`, decimal precision and nullable unavailable values. Check the agreed handling of CP's own source. |
| PMS-API-20 | CP requests partner review pages from Rating Sharing. The originating portal retains review authority. | Verify provider/source addressing, allowed public fields, ordering and continuation. Separate an empty page from an unavailable source. Expired, wrong-scope or malformed cursors cannot produce a page. |

## Adoption checklist

- [ ] Confirm the source/requester topic pairs, service identities, ACL directions, response keys and header rules from Part 5 §§2 and 4. Test that CP cannot consume its own requests or apply a reply from the wrong source or provider.
- [ ] Confirm the public projection in §§3.5–3.7 and §6. The agreed local PP feed under #268 excludes internal review IDs and uses its own display schema. Part 5 proposes `reviewId` and `updatedAt`. Review their scope with both teams before any PMS projection uses them. Reuse active-review reads where appropriate and maintain separate DTOs for the two contracts.
- [ ] Decide the agreed timeout, resend and cursor-expiry rules. Confirm source freshness and decimal/rounding examples under §§3.3–3.4. Keep local PP statistics (#107) and its distinct-host recovery (#103) as their own test runs.
- [ ] Record the adopted spec and each deployed CP/PMS build before paired replay. Link the authorized broker configuration and the team decision under #98.

## Paired replay

Use two synthetic eligible providers with distinct owners and seed one known review per source plus an unrated source. Use the same originals when resending. Before creating or changing fixture data, record each expected value from the adopted examples. Record the request direction, sanitized provider and correlation aliases, retry counts, accepted reply count and exact builds. Run delayed, duplicate and wrong-source replies, restart while a request is outstanding, then confirm the fresh recovery response. Preserve at most one accepted result per logical request.

Reuse the [API #43 examples](https://github.com/ISYS3462-Squad10HN/api-contract/pull/43) for offline partial-summary checks. Feed the joint evidence into #81 once the partner run completes. Prepare a disable and rollback sequence with the owners and confirm readiness before any transport is activated.

## Offline replay check

Run the synthetic test cases, then run the same checker against sanitized evidence from the paired replay.

```sh
node --test verification/pms-ratings-replay.test.mjs
node verification/pms-ratings-replay.mjs path/to/sanitized-replay.json
```

Use a JSON array with one case per original request. Each case records `operation`, `squad`, and synthetic `provider` and `correlation` aliases, with ordered `events`. For batched summaries use a consistent alias for the complete ordered provider list, and check each individual row against the adopted payload schema separately.

| Event `kind` | Record |
| --- | --- |
| `request` | `topic`, `sender` (CP or PMS), `type`, `squad`, `provider`, `correlation`, `key`, `replyTo`, and one-based `attempt`. |
| `reply` | The same route fields as the request except `replyTo` and `attempt`. Also record `accepted` as observed at the recipient. Keep deliberately mismatched values distinct when sanitizing them. |
| `restart` | Record at its point in the timeline. Keep all sends and receives for the original request in this case. |
| `timeout` | Record only when the requester abandons its correlation. Keep any late replies in the case. |

The command fails if any of the four operations lacks an accepted response or if a trace contradicts the draft’s addressing or one-accepted-reply rule. Verify payloads and success/error outcomes, retry deadlines, restart behavior and ACLs against the source records as separate acceptance checks. For PMS-API-18 relayed from PMS-API-20 also cross-reference the matching cases and verify the shared correlation. The checker does not connect to Kafka or validate those source records.
