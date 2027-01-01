# Hotel details: public review pages (proposal)

**Status:** CP-only proposal for #267 and #89. Not a deployed API or adoption of PMS Part 5. Readers, gateway route and transports stay disabled until separately approved.

## Requirement and ownership

[Customer Portal SRS v1.2](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/acd7889c3fb8726f27c154f2ee109ccfbbc9352a/assignment-requirements/CustomerPortalSRS_v1.2.pdf) §1 calls for provider ratings and reviews across platforms, §2.4 (CP-SEARCH-S03) places room listings on the selected provider page and §2.6 makes each review provider-level, not room-level. CP-RATING-S02 is the signed-in **own review** workflow; it does not make that endpoint a public feed. Section 3 permits only squad-agreed data. [The Dec 8 lecturer clarification](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/acd7889c3fb8726f27c154f2ee109ccfbbc9352a/assignment-requirements/pms-requirements/01-pms-requirements.md#13-tr%E1%BA%A3-l%E1%BB%9Di-tr%C3%AAn-project-discussion-ng%C3%A0y-2026-12-08) confirms that ratings and reviews need to be visible to customers of the other platform for full credit. For BE-U09 and INT-U01–03, a local fixture does not establish actual partnered Kafka interoperability.

[Team 18 message 31](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/acd7889c3fb8726f27c154f2ee109ccfbbc9352a/technical-documents/external-systems/phase-4-payment-contract-details/answers/31-team-18-ratings-to-team-19.md) identifies the hotel page as the place to show reviews from the other CP. [Team 19 message 32](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/acd7889c3fb8726f27c154f2ee109ccfbbc9352a/technical-documents/external-systems/phase-4-payment-contract-details/answers/32-team-19-ratings-answer.md) accepts ten newest-first reviews per source, no retained review text in PMS, and weighted ratings with a local-plus-partial fallback for locally owned shared providers. [PMS #19](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/19), merged as Proposed, supplies the current wire details in [Part 5 §§3, 4 and 6–8](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479cb7032bdf30ed99678cc7bcb2f33afd6e/technical-documents/pms-contract/05-rating-operations.md).

| Case | Rating on the hotel page | Review tabs on the hotel page |
| --- | --- | --- |
| Our provider, not shared | This CP's verified summary only. | This CP's public reviews only; no PMS call. |
| Our provider, actively shared | This CP's one-decimal summary plus other-source rows from PMS-API-19, weighted by count and rounded half up. An outage leaves the verified local rating and a partial-coverage notice. | This CP shows its own reviews; a separate partner tab uses PMS-API-20 after adoption. |
| Partner provider, actively shared | Display the PMS-API-03 combined rating as delivered. Never add CP's local ratings again; PMS-API-02 uses the same semantics on search results. | This CP can show public reviews its own customers wrote for that validated provider; other-platform reviews come from PMS-API-20 after adoption. Provider ownership does not determine who wrote the reviews. |

Keep room listings, dates, branch identity and room links on the existing `/providers/{providerId}/rooms` hotel page. The existing individual room page continues to supply inventory/detail and checkout. Review reads must not block, replace or reorder either listing journey. On all-path success, show “No reviews yet” only when all applicable sources have returned a verified zero/empty result. A missing source, empty local page or lookup error is not proof that the hotel has no reviews. Preserve `asOf` and `missingSources` on an authoritative rating. Part 5 refreshes on demand after ten minutes and retains a usable source summary for at most 24 hours; the browser never treats missing data as verified zero. All sources missing means null average/count/time, not a zero-star score. Missing reviews and missing aggregate are distinct.

## Proposed browser contract

`GET /providers/{providerId}/reviews?cityCode=…&source=local|partner&limit=10&cursor=…` through the Customer Portal gateway. The browser uses the same city and canonical provider from the successfully resolved hotel page. `providerId` is a UUID; `cityCode` must match a currently allowed market; `source` is required and selects a UI tab, never a squad, broker, topic, owner or authorization grant. `limit` is optional (1–10, default 10). An omitted cursor starts at the first item; no duplicate query parameters or unknown inputs. Review reads work independently of check-in, room count, payment and login state; agree the same visitor-access rules as public catalogue browsing before enabling the route.

Success, including an empty source page, is HTTP 200 with `providerId`, `cityCode`, `source`, `items` and `nextCursor` (opaque string or null). The browser checks the echoed scope and ignores stale responses after navigation. The following illustrative page shows a preset-only review:

```json
{
  "providerId": "18d51a0e-e800-4c2c-a284-de98d92fc15c",
  "cityCode": "VN-HAN",
  "source": "partner",
  "items": [
    {
      "reviewId": "2c2602ef-6289-42a5-9b50-bd5c6aae8c54",
      "reviewerName": "Anonymous",
      "overall": 4,
      "subcategoryScores": { "SERVICE": 4 },
      "presetFeedback": [{ "subcategory": "SERVICE", "label": "Helpful staff" }],
      "comment": null,
      "createdAt": "2026-12-30T03:00:00Z",
      "updatedAt": "2026-12-30T06:00:00Z"
    }
  ],
  "nextCursor": null
}
```

- Use a stable source-scoped public UUID for duplicate suppression across pages, never the private review row key, a customer identifier or a booking/order ID. Local publishing needs an approved opaque identity mapping; accepting an already-public partner review UUID requires verified source and contract scope. `reviewerName` is the already-public display label or “Anonymous”; no identity lookup, contacts, profile data, booking/payment references, preset IDs or raw upstream fields.
- Overall is independent and 1–5. Subcategory scores are independently optional (`SERVICE`, `FRIENDLINESS`, `ROOM`, all 1–5); use null when none are supplied. Preserve up to six public preset labels (at most two per scored subcategory, each 1–120 characters), including preset-only reviews with null comments. Preserve optional comments up to 1,000 Unicode-whitespace-separated words and existing write-side acceptance; bound the encoded response, not each comment by an unrelated byte cut. Render comments and labels as plain text. Exclude deleted/archived entries and keep creation order after edits; `updatedAt` never changes position.
- Newest creation first with a stable source-side tie-break; PMS-API-18 orders ties by its public review UUID. Preserve the server order in the browser rather than re-sorting ties by displayed IDs. Fetch the next page of a source only using that source's continuation. Never concatenate/sort two independently paged sources into one cursor. A response may have fewer than ten items and still provide a cursor when the full JSON byte budget requires it; issue continuation from the last emitted review. Do not truncate a field to fit or advance past an omitted review.
- The proposed browser cursor is a short-lived opaque random token separate from raw PMS, local PP and private My Reviews cursors. Bind it to provider, market, validated owner, source CP, schema version and the originally authorized seek position; expire it server-side and cap encoded HTTP size. Reject wrong scope before a shard or PMS operation. Store only safe continuation state for the lifetime needed to page, not review body or customer data. Keep opaque upstream tokens private, redact tokens in access/error logs and do not serve paginated review responses from a shared cache. The proposal uses `Cache-Control: no-store`; Part 5 permits at most 60 seconds of requester cache, not permanent copies.

| Result | Proposed behavior |
| --- | --- |
| 200, items empty | No reviews for this source only. If the other source is missing, disclose incomplete coverage. |
| 400 invalid request | Invalid IDs, market syntax, selector, limit or duplicate parameters; no read. |
| 400 invalid cursor | Expired, tampered or wrong-scope cursor; restart only this source. Never echo the cursor. |
| 404 not found | Hotel not currently visible in this market, withdrawn or not eligible for the selected shared source. No alternate owner, unrelated shard scan or mock fallback. |
| 429 throttled | Existing gateway limits and Retry-After; keep room listings and existing pages intact. |
| 503 unavailable | Verification, required shard/cursor store, partner or broker unavailable, or invalid partner response; report retry, not empty/zero. Retry never drops the verified scope. |

## Service boundary and release

1. Gateway routes only the explicit public GET when approved and enabled. Do not relax private `/reviews` ownership/authorization, add a public wildcard route, accept browser internal identity headers or expose an internal Review Service route on public ingress.
2. Discovery resolves and validates the authoritative market, provider and listing/owner, independently of search history and on every first page, retry and next page. For a foreign provider this is the scoped PMS provider/detail path; for our provider it is the trusted local catalogue. Eligibility to request a partner page additionally requires confirmed PMS sharing, not a guess from country, provider identity or aggregate presence. Reject a withdrawn/changed scope even if a cursor was issued before withdrawal. A failed owner lookup is not permission to use stale catalogue data.
3. For the local page, use a narrow vetted service-to-service reader in Review Service with an explicit authenticated Discovery caller and trusted reviewed provider-to-primary routing. Query only active public data written by this CP's customers. Reject unavailable/unverified routes instead of reading other shards or substituting empty. Reuse seek order and projection principles, not the local Provider Kafka grants or private My Reviews DTO.
4. For a partner page, after adoption determine the other participating CP from the configured source set (currently Squads 9 and 10); it is not the provider owner's squad, so a Squad 4 provider still uses the applicable CP sources. Use the separate PMS-API-20 requester exchange and preserve validated requester/provider/partner/correlation and deadline binding. The PMS response envelope names the requester; do not infer a responder's source from that field. Verify the linked source exchange in paired evidence. PMS-API-18 answers the separate source request from the same CP's own data. Require broker owner approval, least privilege, agreed retries, one accepted response, and both review-response topics' one-hour retention. No direct browser Kafka, local PP public-feed reuse, partner storage or synthetic fallback.
5. Keep the approved pin/runtime handoff, handler registration, browser reader and gateway settings off until owners review the contract and acceptance passes. Roll back by stopping browser reads and disabling the route/handlers without touching review writes, existing listings or local PP statistics. Do not turn the public projection into a persistent copy of another CP's reviews.

## Acceptance before activation

| Check | Evidence required |
| --- | --- |
| Hotel layout and cold links | A visitor opens a provider from search and a cold URL; matching room listings remain visible and room detail still works. On phone and desktop check headings, keyboard focus, load-more/retry and independent review loading/failure states. |
| Aggregate separation | Verify second-source absence versus two-source zero; use the 4.0/10 + 4.6/30 tie (4.5/40). A foreign provider shows the PMS result once. Own shared provider adds only other-source rows; own unshared provider does not call PMS. |
| Scope and recovery | Invalid city/provider route, unauthorized internal caller, final listing withdrawal during pagination, cross-provider/market/source/owner cursor replay and failed verification cannot reach unauthorized shard or broker work. No public review route or review network requests with flags off. |
| Review pages | More than ten reviews and tied timestamps; insert/edit/archive between pages. No duplicates, holes, position changes on edit or archived data on a new page. Short byte-bounded pages resume at the last emitted item. |
| Privacy and failure | Preset-only and 1,000-word reviews work, display malicious-looking text literally, scope is preserved during timeout/retry and no internal identifier, contact, raw cursor or review payload reaches logs. Failed dependency is unavailable, not an empty page; available local content survives a partner outage. |
| Partner demonstration | Both CPs serve and request real pages for the same shared hotel, preserving provider/source identity and deadlines; verify TLS/ACLs, expected retry/one accepted reply, edit/archive visibility and retention. Record exact contract pins, build revisions, sanitized traces and independent sign-off under #89/#98/#267 and #81. Source/fixture/browser results are not signed Testing or paired Kafka proof. |

Tracked work: [CP #89](https://github.com/ISYS3462-Squad10HN/customer/issues/89), [CP #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98), [CP #267](https://github.com/ISYS3462-Squad10HN/customer/issues/267), [CP #81](https://github.com/ISYS3462-Squad10HN/customer/issues/81). The PP-facing [CP #268](https://github.com/ISYS3462-Squad10HN/customer/issues/268) and [PP #165](https://github.com/ISYS3462-Squad10HN/provider/issues/165) remain separate. Owners: Nam for CP Discovery and review of browser contract, Hùng for Reviews/PMS scope, Phong for failure/replay review; partner and broker owners confirm the cross-squad activation window.
