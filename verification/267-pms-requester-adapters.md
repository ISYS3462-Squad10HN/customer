# PMS ratings requester implementation boundary

Related [#267](https://github.com/ISYS3462-Squad10HN/customer/issues/267), [#89](https://github.com/ISYS3462-Squad10HN/customer/issues/89) and [#98](https://github.com/ISYS3462-Squad10HN/customer/issues/98). The wire adapter targets [PMS Part 5 at `0ebe479`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/pms-contract/05-rating-operations.md) §§3–4 and 6–10, still Proposed.

## Source boundary

- PMS-API-19 requests other-source rows for an authoritatively verified own shared provider. Weight them together with the full active local summary rounded to one decimal. Preserve the oldest included `asOf`, reject mismatched and duplicate source rows and treat expired or unavailable sources as missing. An unshared own provider uses only local data and never requests PMS. A foreign provider's combined rating comes directly from Discovery's PMS-API-02/03 result; this path does not recompute it.
- PMS-API-20 requests pages for a verified provider and the configured other CP, not the provider's owner. Validate the exact reply topic, Kafka key, correlation, requester squad, type and union before reading results. Both source and requester legs must be verified during paired acceptance. Timeout and invalid/delayed replies are not a verified empty page. The requester rejects continuations that do not advance or cannot fit its 64 KiB encoded request budget; confirm this limit with both runtime owners before activation.
- A future verified hotel reader resolves market and owner on every page. Local and partner sources do not share cursors and never fall back to one another. The local reader uses only the approved Review Service primary mapping. Exposing either reader requires the approved stable public ID resolver; local private row keys are never valid public IDs.
- Browser continuations are server-side random handles. Their in-memory scope includes provider, city, owner and selected source. The stored seek position or upstream token is bounded and expires without persisting a page. UUIDs, partner tokens and item contents are not diagnostic text. A restarted worker or evicted handle requires a fresh page; plan multi-replica continuation ownership explicitly before wiring the browser route.

- The dormant composition now preflights the proposed complete 1 MiB UTF-8 response envelope (including a fixed-length browser cursor). Local readers may emit an ordered bounded prefix and seek from the last returned row; partner pages are forwarded whole or refused unavailable without issuing a new cursor, retaining the old continuation for manual retry. No new HTTP response schema is adopted by this check; the eventual route must use the agreed serializer and validate the exact outbound bytes before dispatch.

## Verify

```sh
mvn -B -ntp -pl services/review-service -am \
  -Dtest=PmsRatingRequesterTest,HotelReviewPagesTest,PublicReviewFeedTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Exercise local-only/unshared, partial source, verified zero and all missing; exact 24-hour expiry; weight/rounding; topic, broker reply key and requester identity; preset-only text; short non-final pages; and provider, city, owner and source cursor binding. Keep the local PP feed's authorization and output unchanged.

## Not yet activated

No HTTP route, Spring component registration, Kafka listener or producer, access grant, deployment value or database migration is added. Review the proposed public HTTP contract separately, approve the exact scope/owner resolver and opaque public ID mapping, then wire the approved broker worker and HTTP response serializer. The proposed page read has one attempt, with no automatic retries. The broker worker must cap in-flight reads, enforce readiness/deadlines and accept at most one terminal reply; do not introduce retry or cache policy through a fixture. Full paired verification, an adopted revision, live listener/ACL setup, signed Testing and the public hotel route remain open.
