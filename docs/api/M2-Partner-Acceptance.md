# M2 Discovery and partner acceptance

20 December · [CP #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98) · [Squad API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11)

## Revisions and responsibilities

[API 65f71cf](https://github.com/ISYS3462-Squad10HN/api-contract/tree/65f71cf/API%20contracts) and [PMS 286f7af9](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/286f7af9/technical-documents/pms-contract) are the upstream comparison revisions. Keep the Customer baseline below until the corresponding readers and partner tests pass. No live transport is enabled here.

| Interface | Reference | Owner and acceptance |
|---|---|---|
| CP browser and local PP | [Schemas at c00d75c](https://github.com/ISYS3462-Squad10HN/api-contract/tree/c00d75c/API%20contracts), [checks at e8b4b69](https://github.com/ISYS3462-Squad10HN/api-contract/tree/e8b4b69/scripts) | Nam checks reader compatibility. Bảo supplies PP fixtures. [Exact search](https://github.com/ISYS3462-Squad10HN/api-contract/pull/13) and [branch lookup](https://github.com/ISYS3462-Squad10HN/api-contract/pull/35) still require coordinated release. |
| Shared listings | [Part 1 at bba79e556](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bba79e556/technical-documents/pms-contract/01-search-operations.md) | Nam owns [routing](https://github.com/ISYS3462-Squad10HN/customer/issues/79) and [fresh links](https://github.com/ISYS3462-Squad10HN/customer/issues/92). Hùng coordinates the broker test. |
| Shared payment | [Merged Part 4 at bda8dc264](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264/technical-documents/pms-contract/04-payment-operations.md) | Vinh records approved origins, exact order recovery and reciprocal sandbox evidence under [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203). Only the owner collects and refunds a shared stay. |
| Ratings | [Part 5 merged as Proposed](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/19) · [Earlier local examples #36](https://github.com/ISYS3462-Squad10HN/api-contract/pull/36) | Hùng verifies the four PMS operations, independently of local PP statistics and the separate public feed agreed in API #41. |
| Evidence and rollout | [Contract inventory](https://github.com/ISYS3462-Squad10HN/customer/issues/202) · [joint test](https://github.com/ISYS3462-Squad10HN/customer/issues/81) | Preserve M1. Record merged revision, deployed digest, environment, anonymized correlation, expected and actual response, independent reviewer and exceptions per path. |

## Offline checks for partner changes

The required Java jobs run these tests when the corresponding service or its test resources change. Both tests check the exported JSON against a SHA-256 pin, allowing Windows line endings. They read no credentials and make no network calls.

| Exchange | Fixture and test | What passes |
|---|---|---|
| Local PP ratings | [Provider examples](../../services/review-service/src/test/resources/provider-ratings.json) from [AsyncAPI](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-provider.asyncapi.yaml) | `ProviderContractTest` sends the two-provider request through the Kafka adapter with a stubbed statistics service. It compares the key, topic, correlation and full success and failure payloads. A scalar ID list must fail validation. |
| PMS cities, proposed | [City examples](../../services/discovery-service/src/test/resources/pms-cities.json) from [Part 1 §6](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bba79e5560a10367069068782602bcc52c8e6fba/technical-documents/pms-contract/01-search-operations.md) | `CityListContractTest` preserves the pinned Squad 9 example and derives a Squad 10 request and reply with Bangkok and Hanoi as Squad 9 markets, ordered by country code and then city name. It checks the shared ownership map, rejects local markets, mismatched country and correlation, and wrong types, and checks a synthetic retryable error from §11. The codec has no broker connection. |

Run both from the repository root with Java 25:

```sh
mvn -pl services/discovery-service,services/review-service test -Dtest=ProviderContractTest,CityListContractTest
```

For a coordinated update, record the agreed interface revision and affected readers in [#98](https://github.com/ISYS3462-Squad10HN/customer/issues/98). Compare the schema and examples with the previous pin. Update the full commit and blob IDs in the [maintainer exporter](../../verification/export-partner-examples.py). With Python, PyYAML and authenticated GitHub CLI access to both sources, run `python verification/export-partner-examples.py`. Inspect the fixture diff before updating the test checksums. Submit the fixtures, reader changes, tests and references together for independent review. Reverting that change restores the earlier pins.

These checks cover the examples above. They cannot detect unadopted upstream changes. Other PMS operations, actual partner listeners, routing and replay still need separate evidence under [#81](https://github.com/ISYS3462-Squad10HN/customer/issues/81).

## Shared ratings

[PMS Part 5](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/286f7af9/technical-documents/pms-contract/05-rating-operations.md) has Team 19 approval on c88cf4a. The upstream merge still calls it Proposed. Hùng coordinates the other teams’ confirmations, wire tests and reader readiness. PMS-API-17 and 18 serve source summaries and reviews. CP requests partner summaries and reviews through 19 and 20. The PP summary operation remains PMS-API-16. Keep these apart from local PP statistics and the public reviews pair.

For Discovery, a missing source cannot establish zero reviews. With no usable source the average, count and asOf are null. Show “No reviews yet” only if every expected source reports zero. With partial coverage, show the available rating and flag missing sources. Apply decimal half-up to the count-weighted average at one decimal. The oldest included asOf controls freshness. Require explicit missingSources and verify the 24-hour boundary before mapping these fields into the browser. The current catalogue projection does not prove support.

## Discovery component boundary

The browser calls the CP gateway. Discovery validates one market and delegates local JP/KR to the existing catalogue. The remote application adapter requires an explicit SharedCatalogue.Gateway bean. This change supplies no live bean, remote destination switch or payment action. The existing UI only offers registered local markets. A browser owner check can reject a forged result but cannot grant access.

For VN/TH require SQUAD-9, for FR/DE require SQUAD-4. Keep SQUAD-10 in every request envelope. The broker adapter must validate the authenticated reply, correlation, operation, IDs, branch city, time zone, public media origins and complete metadata before projecting data. Map decimal USD exactly. Reject a missing nextCursor field before projection. A JSON null means the last page. Keep owner IDs unchanged. Never infer availability from a listed count.

| Browser operation | Discovery → PMS | Failure handling |
|---|---|---|
| Search | Resolve PMS-API-01 then 02 ALL. PMS ANY is independent of the disabled local FULL_TEXT_V1 reader under [#104](https://github.com/ISYS3462-Squad10HN/customer/issues/104). | For a ten-minute ANY snapshot, PMS skips withdrawn or expired listings and scans until full or exhausted. A short final page requires a null cursor. CP defensively skips advancing empty pages and rejects a short nonempty ANY page with a continuation. Propagate INVALID_CURSOR. Reject a repeated cursor or work beyond ten pages. |
| Provider room list | Resolve 01 and 03, then aggregate 04 with limit 50 and at most ten pages. | Require each room to belong to a branch returned for the provider and market by 03. Reject mixed ownership, duplicate rooms, conflicting public addresses and a lost later page. Return no partial list. Revisit the 500-room ceiling with the owner before enabling a larger catalogue. |
| Cold detail | Resolve 01 and 03 then 05 using the original provider and room. | Malformed market input yields 400. Definitive absence yields 404. A missing partner adapter, timeout or malformed reply yields 503. Recheck branch binding and party at first quote before allowing checkout. |

The [published PMS Part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/286f7af9a97d96ced0090f931fa7983572b0f58d/technical-documents/pms-contract/01-search-operations.md#8-pms-api-03-provider-details) supplies branch IDs and cities on 03 and a branch on 04 and 05. Discovery checks those original IDs on every room page and cold detail. A same-owner room in an unlisted branch is a source inconsistency and returns 503. A definitive provider or room miss still returns 404. Part 1 does not accept `branchId` on a room-list request. Shared branch-filtered paging needs a PMS decision. The local PP party and branch lookup proposals are tracked separately in [API #35](https://github.com/ISYS3462-Squad10HN/api-contract/pull/35) and the [selection handoff in #243](https://github.com/ISYS3462-Squad10HN/customer/pull/243).

Discovery owns only public catalogue projections. The existing controllers return no-store. When caching is enabled, bind local keys to stay and party, remote keys to validated owner, market, mode, filters and cursor. Invalidate on registry changes and withdrawals. Never cache failure as empty, cache a quote or let a late response replace a newer one. Commerce owns quote handles, accepted terms, order and payment recovery. No partner database access.

## Replay plan

Run the Java tests with Java 25 from the repository root using `mvn -pl services/discovery-service -am verify`. SharedCatalogueTest exercises a synthetic gateway. RoomLookupHttpTest passes through the HTTP controller. The browser tests in providerSearch.test.ts cover owner and inventory decoding.

For [#113](https://github.com/ISYS3462-Squad10HN/customer/issues/113) use the same authorized fixture and build through the gateway and directly at Discovery. Run `node scripts/verification/discovery-replay.mjs https://YOUR-TEST-ORIGIN/api` against the fixture gateway, or supply the direct service base without /api. Only the test operator should supply a configured origin. The command sends three read-only queries and emits no bodies or tokens.

1. Check search with limit one. An EXACT reply must echo the mode. Exclude a provider whose filters match different rooms. An echoed empty reply is a valid 200. Missing echo or unavailable source is 503. Only cursor errors restart paging.
2. At the approved fixture gateway, inject 429 with Retry-After, stalled 200, replica outage and recovery. Keep visible rows. Check request counts and trace IDs. Measure the two-second query target separately from the ten-second browser budget under [#85](https://github.com/ISYS3462-Squad10HN/customer/issues/85).
3. On the joint broker, drop the first reply. Resend with the original correlation as agreed. Demonstrate one accepted response and discard duplicates and late replies. Change the registry between reads and reopen the same authorized branch with no history. Test one mismatched owner and one withdrawal.
4. Under [#108](https://github.com/ISYS3462-Squad10HN/customer/issues/108) compare the same listing at both ends. Preserve dates, party and original IDs through sign-in, verify an owner quote and test an unavailable partner. Disable CP sends before listener rollback.

These scenarios require the gateway, live listeners and owner test data. Local mocks only establish the controller and application behavior.

## Local checkout recovery

[API #28](https://github.com/ISYS3462-Squad10HN/api-contract/issues/28) · [decision and broker fixtures #41](https://github.com/ISYS3462-Squad10HN/api-contract/pull/41) · [browser examples #34](https://github.com/ISYS3462-Squad10HN/api-contract/pull/34). CP-BOOK-S01/S02, CP-MONEY-M01/U01/U04 and TW-S06. The adopted revision above stays in force. [Quang confirmed the local rules](https://github.com/ISYS3462-Squad10HN/api-contract/pull/41#issuecomment-7879725912) and [Khôi checked the revised examples](https://github.com/ISYS3462-Squad10HN/api-contract/pull/41#pullrequestreview-6429151089). API #34 and #41 are merged.

Vinh owns [the quote](https://github.com/ISYS3462-Squad10HN/customer/issues/83) and [capture and recovery](https://github.com/ISYS3462-Squad10HN/customer/issues/96). CP verifies the local processor result. PP checks the authenticated CP evidence against the accepted quote, customer, order, stay, reference, amount and currency. PP owns inventory and the decision. CP executes and reports each authorized settlement once.

| Sandbox case | Evidence required before activation |
|---|---|
| Expiry 15:00 UTC, PP receives at 15:00:02 | Verified capture at 14:59:59 permits a stock check. Capture at 15:00:00 or later cannot book. Reconcile the original charge before fresh acceptance. No stock hold or second charge. |
| Lost response or browser exit | Recover the original intent before validating a new quote. Unknown capture stays RECONCILING_PAYMENT. Verified capture with unconfirmed delivery stays RECONCILING_DISPATCH. Only a definite processor decline gives 402. |
| No create outcome at 15:05 for the timely example | CP checks status five minutes after the later of capture and expiry (`max(capturedAt, expiresAt) + 5 min`), even without a browser. FOUND resumes the reservation. UNKNOWN stays open. Elapsed time never authorizes another payment or a refund. |
| Create races refusal | PP atomically records one reservation or a closed order with a stable revision and refund action. Drop the reply and restart both services. Replay must preserve the same outcome. CP reconciles the original paymentActionId before retry and reports verified recovery with a higher settlementRevision. |
| Quote cleanup | Retain immutable evidence for at least seven days after expiry, extended for unresolved orders. Keep durable decisions for replay. Missing evidence requires reconciliation. |

Use synthetic data first. Record both service commits, the original order, redacted payment evidence, stock counts and settlement count. Keep the route disabled until the sandbox and partner replay checks pass. Roll back to the pinned readers while preserving open attempts and settlement keys.

## Shared owner changes

[PMS Part 4 §3 at bda8dc264](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264/technical-documents/pms-contract/04-payment-operations.md#L77-L81) governs shared stays. The owner collects and refunds. Its verified paid_at may equal expiresAt. The agreed local rule requires capture strictly before expiry. Never send a local payment token to PMS.

When switching owners, omit replacesOrderId. The switch, old-tab return and recovery job compete for one durable, atomic decision on the original order. Test both orderings with the partner.

| Race winner | Required joint replay |
|---|---|
| REPLACED | Return from the old tab after payment and run recovery. No path may enqueue or send the old create. The old owner refunds unused payment. CP displays that order’s FUNDS_UPDATED independently and must not promise that only one charge is possible. |
| CREATE_QUEUED | Commit the decision and exact create together. Crash before send, restart and recover the original orderId, pmsBookingId, correlationId and payload within the agreed create window. A late replacement response cannot cancel the original booking or authorize another payment. |

After CREATE_QUEUED, show the original order’s current state. Withhold a separate stay’s paymentUrl until the customer explicitly consents to that specific quote. Enforce the stored decision and consent on the server after reload, replay and an old-tab return. Test before and after consent. If the quote expires, obtain a fresh ordinary quote without replacesOrderId and ask again.

[Customer #203](https://github.com/ISYS3462-Squad10HN/customer/issues/203) proposes an additional CP rollout guard. Wait for confirmed unpaid closure or authoritative reconciliation of the earlier session before offering another payable session. This proposal is separate from PMS Part 4 and cannot replace the atomic decision or explicit consent. Keep the shared route disabled pending coordinated adoption and joint evidence.
