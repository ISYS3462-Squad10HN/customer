# M2 partner discovery and booking boundaries

Team 19 · Squad 10 Customer Portal · 16 December 2026 · [#79](https://github.com/ISYS3462-Squad10HN/customer/issues/79) · [#98](https://github.com/ISYS3462-Squad10HN/customer/issues/98)

Use this design with the [M2 C4 views](M2-C4-Views.md). The M1 diagrams, data models, walkthroughs and four pinned PMS files record the earlier submission. Their requester-capture and PP rating-snapshot assumptions do not apply to M2.

## Decision status

| Scope | Decision and implementation boundary |
|---|---|
| Partner search | Team 19 reviewed [PMS Part 1 at `1113f6e`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/1113f6ec6c70b1bb52266136b9e78f6dc9aebca1/technical-documents/pms-contract/01-search-operations.md). Team 17's response 86 reports agreement on addresses, branch filtering and reading past withdrawn results. These additions still need the separate Part 1 revision and joint tests. |
| Running code | The Discovery port, HTTP mapping and web views support the rules below. Only the test application supplies a partner catalogue. A missing binding fails closed. No live partner market or payment is enabled by this change. |
| Payments | [Merged PMS booking decision](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/2da90ae1b85894d9a228fd692540a812fa710192/technical-documents/pms-contract/02-booking-operations.md#L89-L94) selects `OWNER_COLLECTED`. [Part 4 at `260aa85`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/260aa85a155605ecbfd1d6f86a9445472d6efda6/technical-documents/pms-contract/04-payment-operations.md) remains under review. Search changes can proceed independently. |

## Discovery flow

1. Resolve the selected city against one trusted market. Japan and South Korea use local PP. Registered Vietnamese and Thai markets use PMS. Verify user-supplied city, country and code against the catalogue. Never fall back to another source. Squad 4's proposed PP-only markets stay disabled.
2. On PMS-API-02 the envelope identifies the requester (`SQUAD-10`). The listing's `squadCode` identifies the owner. Keep it as `sourceSquadId` and retain the original provider, branch and room UUIDs. Send city code, optional filters, match mode, page size and opaque cursor. Stay dates, party size, requested quantity and membership remain outside partner catalogue requests.
3. Default `ALL` keeps the provider-name substring and same-room rules. Explicit `ANY` searches the selected city only. PMS combines terms and filter values with OR. Branch name and formatted address join the existing provider, category, room and amenity terms. Local PP exact search remains independent.
4. Render each returned branch by ID, name and address. **An address hit includes only matching branches.** Keep the supplied order and spelling. Never retest the text, append city, guess a district or expand a hit with all branches from PMS-API-03. Give each branch its own link. A provider header can come from API-03.
5. Carry `cityCode`, `providerId` and the selected `branchId` through reload, retry and every room page. PMS-API-04 filters by branch **before** paging. Omission means all branches of the provider in this city. Reject a conflicting response as a whole. Never trim one received page or retry without the filter.
6. Keep the selected branch in browser navigation. PMS-API-05 uses `providerId`, `cityCode` and the original `roomId`. Check provider, owner, city and room, then compare the returned branch to the selection. Use the room's actual branch name and address in list and detail. No new branch filter is added to detail or quote.
7. Display base USD prices and listed quantities as `CATALOGUE`. They establish neither a room hold nor stay availability. No partner checkout action is offered. Local PP checks the requested stay and returns `STAY_AVAILABILITY`.

### Address ownership

The owner supplies one public `branch.address`. Team 17 combines house number and street with the Vietnamese ward or commune, or Thai tambon and amphoe, followed by the city. Team 20 can collect ward or district separately and compose the existing address. Squad 4 retains district or area when entered. CP stores no inferred address components and requires no separate district validation. A local PP keyword extension or a local Kafka branch filter still needs its own agreement.

### Pagination, cache and failures

PMS owns the ten-minute **ANY order** snapshot. Preserve its order across pages even if ratings change. PMS skips withdrawn listings until an eligible result or the end. A short page may continue. An empty page with a cursor is a source error. Expired `INVALID_CURSOR` offers a page-one restart with the same criteria and no old cursor. Treat a timeout, repeated cursor or mixed-branch result as failure. Never substitute an empty success.

Separate any in-flight requests and future cache entries by source and owner, city, operation, mode, filters, provider, optional branch, room, limit and cursor as applicable. Include stay fields for local availability only. Reset paging on scope changes. Without a freshness and invalidation agreement, use no persistent partner result cache. A snapshot is neither an inventory guarantee nor a rating freshness policy.

## Commerce, Trips and Reviews

- **Local PP** retains the existing CP capture, release, refund and reversal workflow. **PMS** uses owner collection only. The requester never takes a partner card token, charges, distributes funds or refunds the customer. Preserve the CP order, owner reference and relay reference separately.
- Under the pending payment proposal the owner hosts payment and verifies its result. Relay forwards the original `orderId`. Resume the authenticated customer's existing order. Neither a browser return nor `FUNDS_UPDATED` proves creation. Keep an unknown create pending until a definitive booking result. No second charge, speculative refund or invented approval deadline.
- In Trips, keep refund and booking states independent. An `OWNER_REFUND` with `funds.status=PENDING` can show a pending refund while creation is still `OUTCOME_UNKNOWN`. Use the original signed-in order and ignore older refund versions.
- Each CP owns its customers' reviews and computes its summaries. Rating Sharing asks the source CPs. PP must never persist or recompute ratings or consume a rating snapshot. Review text, combined display rules and refresh or stale-data limits remain subject to the shared rating agreement.

### Team 19 readiness for proposed Part 4

| Item | Status and evidence needed |
|---|---|
| Replacement orders | **Design feasibility only.** After an unanswered or retryable replacement O2, repeat its original `orderId`, `replacesOrderId`, content and `correlationId`. O3 may replace O1 only after definitive refusal of O2. Resolve a queued or sent O1 creation first and cancel an existing reservation before replacement. Stop replacement on `PREVIOUS_ORDER_PAID`. |
| Return validation | **Unverified.** Test both `successUrl` and `cancelUrl` through Relay and the owner. Each must be absolute, at most 500 characters, without user information, and match the registered scheme, host and port. The two must differ when fragments are ignored. |
| CP origins | Only development `localhost` is recorded, with HTTP and any port allowed. HTTPS origins for test, demo and production are undecided. Owner checkout domains are separate. |
| Replay | Authorised replay contacts remain undecided. |

There is no confirmed date for signed-in Commerce order retrieval in Trips, the three HTTPS registrations or joint verification of the agreed payment revision and return URLs. The 20 December demo uses fixtures only.

## Verification and release

Run the Discovery Maven verification and web lint, coverage and build. For an isolated demo use the test-classpath `FixtureDiscoveryApplication` on loopback and set `WEB_DISCOVERY_FIXTURE_TARGET` to its origin for Vite development. Search **Da Nang**, select **Any term** and enter **Sơn Trà**. Only Beach House should remain. Load another room, open it, reload and go back. The address must remain **24 Võ Nguyên Giáp, Sơn Trà, Đà Nẵng** on both pages. Repeat with **All filters** to confirm the address alone does not match.

Before enabling a real source, pin the new Part 1 and browser revisions, bind the catalogue to the authenticated PMS transport and verified city list, then run the same checks against the partner. Include an all-withdrawn page with a later eligible item, all remaining items withdrawn, expiry after ten minutes, cross-city and mismatched branch replies, and an unavailable source. Verify production routing separately. Disable the partner market on rollback, without redirecting it to local PP.
