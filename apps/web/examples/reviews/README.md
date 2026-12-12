# Reviews UX (#88)

Related #26, #88, #100, #99, #101, #115 and #173. This branch builds browser review management against the pinned contract; it does not enable a production API, session provider or partner adapter.

## Run and review

From `apps/web`, use Node 24 and the repository lockfile:

```sh
npm ci
npm run dev -- --config examples/reviews/vite.config.ts --host 127.0.0.1 --port 5188 --strictPort
```

Open `/account/reviews`. The explicitly selected fixture server supports direct links and reload on Account/Trips review routes. It never proxies to a live API. Its banner and controls sit outside the actual shared `App`. Identity, owned storage, eligibility, mutation receipts and time are synthetic; none establishes staging, PostgreSQL, PP or PMS integration.

- Account → My reviews lists owned active reviews. Load more traverses the five synthetic rows, retains focus while loading and reaches the first new link. Empty is distinct from unavailable. Refresh starts from the first page.
- Trips → Review your stay opens `/trips/:bookingId/review`. Enter independent Overall and optional Service, Friendliness and Room scores. Each scored category offers zero, one or both of its matching presets. Changing a band clears incompatible selections. Overall has no preset options and is never calculated from subratings.
- The editor shows its CP order context. Unicode whitespace word counting matches the Java foundation's Unicode whitespace rule; characters are Unicode code points. Exactly 1,000 words and 10,000 characters are accepted. The server remains authoritative.
- Publish → owned detail → Edit reuses the editor. An edit sends only changed fields, with `application/merge-patch+json`. An empty comment becomes null, an empty feedback array clears that category, and omitted fields remain untouched. A band change explicitly replaces that category's feedback. A saved category score cannot be removed because the pinned patch does not permit null scores.
- Remove review opens #136's native dialog. Keep review receives initial focus; Escape returns focus to the opener. While removal is pending, focus stays on the persistent dialog heading and Escape is blocked. Success returns to the list with an archive notice. There is no invented archive-browsing operation: archived entries leave the active list and stale owned reads use the same 404 message as missing/foreign records.
- Try `?scenario=ineligible`, `?scenario=pp-unavailable`, `?scenario=empty`, `?scenario=unavailable`, `?scenario=unauthorized`, `?scenario=removed` or `?scenario=lost-write` on a direct link. Changing the toolbar scenario changes the fake backend; use the feature's refresh/retry to observe it. An eligibility outage retains the draft and exposes Retry eligibility check. Definite ineligibility does not become an outage.
- Hold next write pauses a synthetic write for up to five seconds; Release write can finish it sooner when outside a modal. Verify no duplicate submit, lost draft or late redirect when navigating away. Account replacement clears the old draft, read state and per-login mutation registry. A committed old-account operation can still finish; cancellation of a browser request is not rollback.

The shared colour, spacing, field/button and focus tokens are unchanged. This example does not apply the separate Trips red/gold preview palette or introduce another global theme.

## Production integration

Register `reviewPages` from `src/features/reviews/pages.tsx` alongside the other `PortalPages` slots. It supplies `reviews`, `review`, `editReview` and `writeReview`, using the paths already in #173's shared router. Wrap the app with `ReviewsProvider` and supply stable `service`, `eligibility`, a non-secret per-login `sessionKey`, and the session owner's `onUnauthorized`. Service/eligibility/identity replacement remounts the session subtree, clearing personal state. Do not supply a token as the key. The production entry remains unchanged until its real session binding exists.

- SCAFFOLD [Phong / Hùng, #14/#100]: implement the authenticated `ReviewTransport` for `createReviewService`. Honor the supplied same-origin path, cancellation signal, `cache: no-store` and `redirect: error`. Derive customer identity server-side; enforce object authorization on every read/write. Do not expose internal customer IDs, shard routes, JDBC errors or payment material. Verify private/no-store responses, CSRF if cookie-authenticated, real expiry and cross-account requests. The browser decoder is not authorization.
- SCAFFOLD [Hùng / Vinh, #100/#93]: supply the trusted `EligibilitySource`. No eligibility HTTP operation is pinned, so this branch defines no endpoint. Resolve the owning CP booking and evaluate committed evidence, current revision, authoritative zone and first eligible day on the server. Never infer permission from browser time, payment state, a date string or missing reviewId. The UI read has a 10-second deadline and manual retry; the create transaction must still recheck eligibility.
- SCAFFOLD [Hùng / Phong, #100]: the global owned list must be complete before a successful empty page can mean no active reviews. The asynchronous locator index in #181 is not complete merely because it has no row. Return unavailable while the authoritative list cannot be established; the client must not scan shards or add an unpinned completeness field. Detail/edit/archive read the authorized primary after using any locator only as a routing hint.
- SCAFFOLD [Hùng / Nam, #101/#107]: accepted edits/archive must invalidate affected server statistics or make the next authoritative query reflect the change. No review/comment is placed in browser persistent storage or the aggregate cache. This branch does not implement Kafka statistics or PMS publication.
- SCAFFOLD [Hùng / Khôi, #99/#115/#116]: `ReviewEntryLink` accepts trusted eligibility plus the owned CP booking ID and optional existing review ID. Use it in Trips when #166 and the eligibility handoff are ready. The fixture Trips entry proves component composition only. Shared native dialog and controlled multi-select come from #136; no competing shared primitive or global paging abstraction is added.

## Mutation and concurrency boundaries

Requests use only the pinned `GET/POST /reviews`, `GET/PATCH/DELETE /reviews/{reviewId}` and public `GET /reviews/feedback-options`, below `/api`. Accept only the documented success status and JSON content type; discard unknown response extensions. Validate IDs without stripping owner-issued prefixes. The known browser/PP ID-format question remains in API #11.

The frontend does not invent review idempotency keys, ETags, eligibility endpoints or conflict responses. Create uniqueness, row locking, atomic archive, current eligibility and preservation of concurrent untouched fields belong to #100/#181. Two edits to the same field remain subject to the agreed backend policy; a minimal patch is not optimistic concurrency control.

Writes are serialized per booking/review within one login, including edit versus archive after navigation. There is no automatic mutation retry. A lost/invalid success receipt, unexpected success status, timeout, transport failure or 5xx leaves that target uncertain and blocked for this session. Preserve/copy the visible draft and inspect My reviews; do not infer failure or automatically resubmit. An ordinary page reload loses the in-memory registry and does not cancel an operation. Server uniqueness and durable reconciliation remain required. Definitive validation, conflict or missing/foreign responses retain the draft and show a safe message. A mutation 503 is conservatively uncertain because the pinned error shape cannot prove whether a commit occurred; an eligibility/read outage remains explicitly retryable.

On archive, the UI describes active-list/statistic removal only after 204. On 404 during edit/archive it does not invent an ownership or archival explanation. Re-review after archive, automatic visibility changes after cancellation and shared PMS review publication remain team decisions. The current persistence proposal prevents replacement after explicit archive and keeps an already published review active after later cancellation pending policy agreement; this UI does not change either rule.

## Source and requirement trace

- CP SRS v1.2, CP-RATING-S01–S04 and M01–M02; Common FE-L01–L05 and FE-U01–U02, as mapped by [#88](https://github.com/ISYS3462-Squad10HN/customer/issues/88), [requirements coverage](../../../../docs/design/Requirements-Coverage.md) and the [page inventory](../../../../docs/design/M2-Frontend-Page-Inventory.md).
- [Pinned browser OpenAPI 2.0.0-draft.1](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml): review operations, feedback example and merge-patch semantics. The fixture catalogue matches its 18 option codes/labels. [M2 baseline](https://github.com/ISYS3462-Squad10HN/api-contract/blob/cb5fcd8d5330337d3d803ba306354237fab3a630/M2-Contract-Baseline.md).
- [M2 C4](../../../../docs/design/M2-C4-Views.md), [review foundation](../../../../services/review-service/FOUNDATION.md), [customer model](../../../../docs/design/Customer-Data-Model.md#reviews), and [#181 persistence boundary at f43dce0](https://github.com/ISYS3462-Squad10HN/customer/blob/f43dce072187f390ca8f56099d1d97d19976c78b/services/review-service/PERSISTENCE.md).
- Shared PMS [Proposed 0.1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract) and [PMS #12](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/12) remain separate proposals. Provider #57's local comments interface is not approved by an owned-review browser UI. No cross-squad wire, broker or data-sharing scope is changed.
- [Web checklist](../../../../docs/M2-Web-Standard.md), [security policy](../../../../SECURITY.md), [React state reset guidance](https://react.dev/learn/preserving-and-resetting-state) and [native dialog reference](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/dialog).

## Verification

Run `npm run format:check`, `npm run lint`, `npm run typecheck`, `npm run coverage` and `npm run build`. Check the example separately with `npx prettier --check examples/reviews`, `npx oxlint --deny-warnings examples/reviews` and `npx vite build --config examples/reviews/vite.config.ts` (use an output folder outside the checkout for QA).

Tests separate model/decoder/transport checks, per-login write guards, deterministic hook/callback scheduling and static route rendering. Their focus-call assertions do not emulate a browser. Browser checks must separately cover desktop/mobile/reflow, native dialog, focus, account changes, held reads/writes, same-route retries and direct links/Back/reload. Use synthetic data only. An agent's results do not replace owner-run checks or independent review. No PR is created by this branch; do not mark #88 Done before the required independent, staging and deployment evidence exists.

### Local verification · 12 December 2026 ICT

- Base: Customer `ebebda36b46c505e7adb28df2a39a55c21b364a7`. Node 24.16.0; unchanged dependencies and coverage thresholds. Formatting, lint (including the example), TypeScript, production build and separate fixture build passed.
- 208 Vitest cases passed. Overall line coverage: 547/558 (98.02%). Changed executable lines against the base: 446/449 (99.33%). No Java/backend source changed and no backend transaction or partner run is claimed here.
- Edge 158.0.4370.61 through the existing external Playwright tooling: eligible Trips entry, five-row paging/focus, independent Overall, zero/one/two options, band changes, validation-summary focus, safe text rendering, minimal comment patch, archive confirmation, initial Keep focus, Escape/focus return and successful list feedback passed. Checked 1280, 360 and 320px without horizontal overflow or relevant console errors/overlays. Browser plugin was unavailable; no browser dependency was added to the project.
- Separate held-operation checks passed for Unicode boundaries, pending-submit focus, repeated submission, navigating away during save, identity replacement during write, late old-account read suppression, archive pending Escape/focus and protected sign-in return with query/fragment. PP-unavailable retained the draft and recovered on explicit retry; definitive ineligibility stayed disabled. Lost write receipts did not trigger automatic retry. Concurrent archive during editing retained the draft and made the record unavailable.
- A stored preset absent from the current catalogue can be explicitly cleared without changing the score. It is never silently removed from a published review. Saved category scores remain editable but cannot be cleared using an unsupported null patch.
- Structure check: 77 documentation/context files, 373 links/inputs, zero broken. Maintainer Defense: zero new workflow findings against the base; live repository rules/settings are outside that local audit.
- Hosted CI is pending PR creation. `.github/workflows/ci.yml` runs for pull requests or a reusable workflow caller, not an ordinary feature-branch push. Owner-run verification, independent review, production identity/eligibility/list completeness, PostgreSQL, real PP/PMS and staging/deployment evidence remain open.
