# M2 Discovery and partner acceptance

18 December · [CP #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98) · [Squad API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11)

## Revisions and responsibilities

| Interface | Reference | Owner and acceptance |
|---|---|---|
| CP browser and local PP | [Schemas at c00d75c](https://github.com/ISYS3462-Squad10HN/api-contract/tree/c00d75c/API%20contracts), [checks at e8b4b69](https://github.com/ISYS3462-Squad10HN/api-contract/tree/e8b4b69/scripts) | Nam checks reader compatibility. Bảo supplies PP fixtures. [Exact search](https://github.com/ISYS3462-Squad10HN/api-contract/pull/13) and [branch lookup](https://github.com/ISYS3462-Squad10HN/api-contract/pull/35) still require coordinated release. |
| Shared listings | [Part 1 at bba79e556](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bba79e556/technical-documents/pms-contract/01-search-operations.md) | Nam owns [routing](https://github.com/ISYS3462-Squad10HN/customer/issues/79) and [fresh links](https://github.com/ISYS3462-Squad10HN/customer/issues/92). Hùng coordinates the broker test. |
| Shared payment | [Merged Part 4 at bda8dc264](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264/technical-documents/pms-contract/04-payment-operations.md) | Vinh records approved origins, exact order recovery and reciprocal sandbox evidence under [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203). Only the owner collects and refunds a shared stay. |
| Ratings | [Part 5 candidate c88cf4a](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/19) · [Squad proposal #36](https://github.com/ISYS3462-Squad10HN/api-contract/pull/36) | Hùng verifies the four PMS operations, independently of local PP statistics and the proposed public feed. |
| Evidence and rollout | [Contract inventory](https://github.com/ISYS3462-Squad10HN/customer/issues/202) · [joint test](https://github.com/ISYS3462-Squad10HN/customer/issues/81) | Preserve M1. Record merged revision, deployed digest, environment, anonymized correlation, expected and actual response, independent reviewer and exceptions per path. |

## Discovery component boundary

The browser calls the CP gateway. Discovery validates one market and delegates local JP/KR to the existing catalogue. The remote application adapter requires an explicit SharedCatalogue.Gateway bean. This change supplies no live bean, remote destination switch or payment action. The existing UI only offers registered local markets. A browser owner check can reject a forged result but cannot grant access.

For VN/TH require SQUAD-9, for FR/DE require SQUAD-4. Keep SQUAD-10 in every request envelope. The broker adapter must validate the authenticated reply, correlation, operation, IDs, branch city, time zone, public media origins and complete metadata before projecting data. Map decimal USD exactly. Reject a missing nextCursor field before projection. A JSON null means the last page. Keep owner IDs unchanged. Never infer availability from a listed count.

| Browser operation | Discovery → PMS | Failure handling |
|---|---|---|
| Search | Resolve PMS-API-01 then 02 ALL. ANY remains separate for [#104](https://github.com/ISYS3462-Squad10HN/customer/issues/104). | For a ten-minute ANY snapshot, PMS skips withdrawn or expired listings and scans until full or exhausted. A short final page requires a null cursor. CP defensively skips advancing empty pages and rejects a short nonempty ANY page with a continuation. Propagate INVALID_CURSOR. Reject a repeated cursor or work beyond ten pages. |
| Provider room list | Resolve 01 and 03, then aggregate 04 with limit 50 and at most ten pages. | Require each room to belong to a branch returned for the provider and market by 03. Reject mixed ownership, duplicate rooms, conflicting public addresses and a lost later page. Return no partial list. Revisit the 500-room ceiling with the owner before enabling a larger catalogue. |
| Cold detail | Resolve 01 and 03 then 05 using the original provider and room. | Malformed market input yields 400. Definitive absence yields 404. A missing partner adapter, timeout or malformed reply yields 503. Recheck branch binding and party at first quote before allowing checkout. |

The [published PMS Part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264a885acca89a66e044625f4c0b3e548a/technical-documents/pms-contract/01-search-operations.md#8-pms-api-03-provider-details) supplies branch IDs and cities on 03 and a branch on 04 and 05. Discovery checks those original IDs on every room page and cold detail. A same-owner room in an unlisted branch is a source inconsistency and returns 503. A definitive provider or room miss still returns 404. Part 1 does not accept `branchId` on a room-list request. Shared branch-filtered paging needs a PMS decision. The local PP party and branch lookup proposals are tracked separately in [API #35](https://github.com/ISYS3462-Squad10HN/api-contract/pull/35) and the [selection handoff in #243](https://github.com/ISYS3462-Squad10HN/customer/pull/243).

Discovery owns only public catalogue projections. The existing controllers return no-store. When caching is enabled, bind local keys to stay and party, remote keys to validated owner, market, mode, filters and cursor. Invalidate on registry changes and withdrawals. Never cache failure as empty, cache a quote or let a late response replace a newer one. Commerce owns quote handles, accepted terms, order and payment recovery. No partner database access.

## Replay plan

Run the Java tests with Java 25 from the repository root using `mvn -pl services/discovery-service -am verify`. SharedCatalogueTest exercises a synthetic gateway. RoomLookupHttpTest passes through the HTTP controller. The browser tests in providerSearch.test.ts cover owner and inventory decoding.

For [#113](https://github.com/ISYS3462-Squad10HN/customer/issues/113) use the same authorized fixture and build through the gateway and directly at Discovery. Run `node scripts/verification/discovery-replay.mjs https://YOUR-TEST-ORIGIN/api` against the fixture gateway, or supply the direct service base without /api. Only the test operator should supply a configured origin. The command sends three read-only queries and emits no bodies or tokens.

1. Check search with limit one. An EXACT reply must echo the mode. Exclude a provider whose filters match different rooms. An echoed empty reply is a valid 200. Missing echo or unavailable source is 503. Only cursor errors restart paging.
2. At the approved fixture gateway, inject 429 with Retry-After, stalled 200, replica outage and recovery. Keep visible rows. Check request counts and trace IDs. Measure the two-second query target separately from the ten-second browser budget under [#85](https://github.com/ISYS3462-Squad10HN/customer/issues/85).
3. On the joint broker, drop the first reply. Resend with the original correlation as agreed. Demonstrate one accepted response and discard duplicates and late replies. Change the registry between reads and reopen the same authorized branch with no history. Test one mismatched owner and one withdrawal.
4. Under [#108](https://github.com/ISYS3462-Squad10HN/customer/issues/108) compare the same listing at both ends. Preserve dates, party and original IDs through sign-in, verify an owner quote and test an unavailable partner. Disable CP sends before listener rollback.

These scenarios require the gateway, live listeners and owner test data. Local mocks only establish the controller and application behavior.
