# Customer Portal API

## M2 integration baseline

Customer retains c00d75c as its CP–PP baseline until reader checks and coordinated adoption pass. Compare it with [API 65f71cf](https://github.com/ISYS3462-Squad10HN/api-contract/tree/65f71cf/API%20contracts) and [PMS 286f7af9](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/286f7af9/technical-documents/pms-contract). PMS Part 5 merged as Proposed. See the [acceptance matrix](https://github.com/ISYS3462-Squad10HN/customer/blob/14aac023d0391eb219cb68b882d0013e3f0fe73f/docs/api/M2-Partner-Acceptance.md) for remaining checks. Track evidence under [CP #202](https://github.com/ISYS3462-Squad10HN/customer/issues/202) and [CP #203](https://github.com/ISYS3462-Squad10HN/customer/issues/203).

| Path | Customer Portal rule | Open acceptance |
|---|---|---|
| Local discovery | [API #13](https://github.com/ISYS3462-Squad10HN/api-contract/pull/13) merged. `EXACT` matches the same room, only a typed invalid cursor restarts paging, and an invalid location needs correction. Preserve owner IDs and market; no silent fallback to PMS. | Seeded and existing owner IDs and joint Kafka tests remain open. Branch-aware lookup [API #35](https://github.com/ISYS3462-Squad10HN/api-contract/pull/35) is in review and not adopted. [CP #104](https://github.com/ISYS3462-Squad10HN/customer/issues/104) tracks separate full-text PP search under [API #44](https://github.com/ISYS3462-Squad10HN/api-contract/pull/44); the mode remains off pending coordinated adoption and live ranked replay. |
| Shared discovery | [PMS #12](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/12) merged for Squad 4 participation. `ANY` skips withdrawn or expired rooms and scans until the page is full or the snapshot exhausted. A short or empty exhausted page has `nextCursor: null`. Keep source squad and owner IDs; listed stock does not prove stay availability. No mixed local/PMS pages. | Keep the shared route gated pending real paging/expiry cases under [CP #79](https://github.com/ISYS3462-Squad10HN/customer/issues/79). |
| Local checkout | Local CP checkout uses `paymentMethodToken` and retains the original payment/booking attempt while the outcome is uncertain. It is not an owner-collected PMS entry point. | [CP #96](https://github.com/ISYS3462-Squad10HN/customer/issues/96) and [CP #174](https://github.com/ISYS3462-Squad10HN/customer/issues/174) track sandbox and browser acceptance. |
| PMS checkout and refunds | For shared stays the room owner collects and refunds. [PMS Part 4](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264a885acca89a66e044625f4c0b3e548a/technical-documents/pms-contract/04-payment-operations.md#L77-L81) omits `replacesOrderId` on a cross-owner switch and records one durable `REPLACED` or `CREATE_QUEUED` decision for the original order. After `CREATE_QUEUED`, a separate payable stay requires fresh customer consent. As a proposed Customer Portal safeguard under [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203), not an agreed PMS requirement, before offering another payable session with a different owner, confirm unpaid closure or reconcile the original session with its owner. Preserve the original order while its outcome is unknown. | Keep partner checkout off until [CP #203](https://github.com/ISYS3462-Squad10HN/customer/issues/203) records approved return origins, replay contacts and reciprocal sandbox evidence. |
| Reviews and Inbox | Local statistics, shared PMS snapshots and review text are distinct. The private CP review API is not a partner feed. [PMS #19](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/19) remains a separate proposal. | Fixtures do not verify sign-in, live delivery or joint Kafka replay. |

## Historical M1 reference


This reference maps the published squad API contract to Customer Portal (CP) services. The schemas and payload examples are maintained in the [shared contract repository](https://github.com/ISYS3462-Squad10HN/api-contract) (TW-S06).

| Contract file | What it defines | Pinned version |
|---|---|---|
| [`customer-portal.openapi.yaml`](https://github.com/ISYS3462-Squad10HN/api-contract/blob/33a8a900b74683998b40e4f7a44593baaf496880/API%20contracts/customer-portal.openapi.yaml) | Browser → CP gateway REST API. OpenAPI 3.1.0, v1.0.0, 40 operations, 53 schemas | `33a8a90` (2026-11-23) |
| [`customer-provider.asyncapi.yaml`](https://github.com/ISYS3462-Squad10HN/api-contract/blob/33a8a900b74683998b40e4f7a44593baaf496880/API%20contracts/customer-provider.asyncapi.yaml) | CP ↔ Provider Portal (PP) and PMS Kafka topics. AsyncAPI 3.0.0, v1.0.0, 18 channels | `33a8a90` |
| [`integration-matrix.md`](https://github.com/ISYS3462-Squad10HN/api-contract/blob/33a8a900b74683998b40e4f7a44593baaf496880/API%20contracts/integration-matrix.md) | Data ownership, request/reply rules, booking and money flow, mock fallback | `33a8a90` |

## Cross-squad PMS contract (M1)

The 2 December joint meeting selected the [shared snapshot at `feeb30d`](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract) as the M1 design baseline. This Team 19 copy keeps the upstream **Proposed** status and open points. It is separate from the local CP–PP contract above and does not claim live integration.

- [PMS source index](PMS-Source-Index.md): every PMS document, its status and where the current version is
- [PMS proposed M1 baseline index](pms-contract/00-index.md)
- [Search operations](pms-contract/01-search-operations.md)
- [Booking operations](pms-contract/02-booking-operations.md)
- [Provider Portal operations](pms-contract/03-provider-portal-operations.md)

## Service names

The contract maps to the five business services in [ADR-002](../decisions/ADR-002-customer-service-boundaries.md). The table distinguishes the proposed bootstrap directories from the merged scaffold that this PR was based on.

| Contract / ADR-002 service | Proposed bootstrap directory | Baseline scaffold directory |
|---|---|---|
| Identity and Profile | `services/identity-service` | `services/identity-service` |
| Discovery | `services/discovery-service` | `services/booking-coordination-service` (search part) |
| Commerce | `services/commerce-service` | `services/booking-coordination-service` (booking part) + `services/payment-service` |
| Regional Engagement | `services/event-service` | `services/event-service` |
| Reviews | `services/review-service` | `services/review-service` |
| Adapters live inside the owning service | — | `services/partner-adapter` |

The M1 design routes REST through Spring Cloud Gateway and uses Eureka to find service instances. The proposed bootstrap locates them in `infra/api-gateway` and `infra/service-registry`. Base URL: `https://{host}/api`.

## REST operations (OpenAPI)

Auth: 🔓 = public, 🔑 = `bearerJwe` access token, 🍪 = `refreshCookie`.

### Identity and Profile

| Method | Path | Auth | Purpose | SRS |
|---|---|---|---|---|
| POST | `/auth/registrations` | 🔓 | Register a local account | CP-REG-S01–S03, M01–M04, U03 |
| POST | `/auth/activations` | 🔓 | Activate from the email link | CP-REG-S03 |
| POST | `/auth/sessions` | 🔓 | Log in with email or phone + password | CP-LOGIN-S01, M01, M02, U02–U04, U06 |
| POST | `/auth/password-resets` | 🔓 | Queue a reset email; the password and any lockout stay unchanged | CP-LOGIN-M02 |
| POST | `/auth/password-resets/confirm` | 🔓 | Set a new password with the emailed token; clears lockout and ends every session | CP-LOGIN-M02 |
| GET | `/auth/sso/{provider}/authorization` | 🔓 | Redirect to SSO provider (302) | CP-REG-U01, CP-LOGIN-U01 |
| GET | `/auth/sso/{provider}/callback` | 🔓 | Finish SSO: return JWE or missing fields, or 409 `EMAIL_TAKEN` if the email already has an account | CP-REG-U02, CP-LOGIN-U01, U02 |
| POST | `/auth/sso/registrations` | 🔓 | Complete an SSO account | CP-REG-U02, U03 |
| POST | `/auth/tokens/refresh` | 🍪 | Rotate refresh token | CP-LOGIN-U02 |
| DELETE | `/auth/sessions/current` | 🔑 | Log out and revoke the session | CP-LOGIN-M03, M04 |
| GET | `/customers/me` | 🔑 | Read own profile | CP-PROFILE-S01, U01 |
| PATCH | `/customers/me` | 🔑 | Edit permitted fields (may move shard) | CP-PROFILE-S01, U01, U02 |
| PUT | `/customers/me/avatar` | 🔑 | Upload avatar → 256×256 WebP | CP-PROFILE-M01 |

### Discovery

| Method | Path | Auth | Purpose | SRS |
|---|---|---|---|---|
| GET | `/providers/search` | 🔓 | Search providers with available rooms | CP-SEARCH-S01, S02, M01–M03 |
| GET | `/providers/{providerId}/rooms` | 🔓 | Available rooms of one provider | CP-SEARCH-S03 |
| GET | `/providers/{providerId}/rooms/{roomId}` | 🔓 | Room details, price, Premium discount | CP-SEARCH-S03 |

### Commerce

| Method | Path | Auth | Purpose | SRS |
|---|---|---|---|---|
| GET | `/memberships/me` | 🔑 | Current tier and Premium period | CP-SUB-S01, S02 |
| POST | `/memberships/premium/checkout` | 🔑 | Pay USD 100 for one year of Premium | CP-SUB-S01 |
| GET | `/bookings` | 🔑 | Booking history in three groups | CP-BOOK-S02 |
| POST | `/bookings` | 🔑 | Pay, then request the reservation | CP-BOOK-S01, S02, CP-MONEY-M01, U01, U04 |
| GET | `/bookings/{bookingId}` | 🔑 | One booking with latest PP outcome | CP-MONEY-S01, U02 |
| POST | `/bookings/{bookingId}/cancellation-requests` | 🔑 | Ask PP to cancel | CP-MONEY-M03, U03 |
| GET | `/payments/{paymentId}` | 🔑 | Payment and escrow state | CP-MONEY-U04 |
| POST | `/webhooks/payments/stripe` | 🔓 (signed) | Stripe events | CP-SUB-S01, CP-MONEY-U04 |

### Regional Engagement

| Method | Path | Auth | Purpose | SRS |
|---|---|---|---|---|
| GET | `/events` | 🔑 | List regional events (locked for non-Premium) | CP-EVENT-S01 |
| POST | `/events` | 🔑 admin | Create an event | CP-EVENT-S01 |
| GET | `/events/{eventId}` | 🔑 | Read one event (Premium or admin) | CP-EVENT-S01 |
| PATCH | `/events/{eventId}` | 🔑 admin | Edit an event (date change moves jobs) | CP-EVENT-S01 |
| DELETE | `/events/{eventId}` | 🔑 admin | Remove an event, cancel jobs | CP-EVENT-S01 |
| PUT | `/events/{eventId}/favorite` | 🔑 | Favorite (Premium) | CP-EVENT-M01, U01, U03 |
| DELETE | `/events/{eventId}/favorite` | 🔑 | Unfavorite, cancel scheduled request | CP-EVENT-M01 |
| GET | `/events/favorites` | 🔑 | Own favorite events | CP-EVENT-M01 |
| GET | `/notifications` | 🔑 | Notification inbox | CP-EVENT-M03, U02, CP-MONEY-M02 |
| GET | `/notifications/stream` | 🔑 | Live notifications (SSE, `Last-Event-ID` replay) | CP-EVENT-M03, CP-MONEY-M02 |

### Reviews

| Method | Path | Auth | Purpose | SRS |
|---|---|---|---|---|
| GET | `/reviews` | 🔑 | Own active reviews | CP-RATING-S02 |
| POST | `/reviews` | 🔑 | Review a provider from the first stay day | CP-RATING-S01–S03, M01, M02 |
| GET | `/reviews/{reviewId}` | 🔑 | Read own review | CP-RATING-S02 |
| PATCH | `/reviews/{reviewId}` | 🔑 | Edit own review | CP-RATING-S02 |
| DELETE | `/reviews/{reviewId}` | 🔑 | Archive own review | CP-RATING-S04 |
| GET | `/reviews/feedback-options` | 🔓 | Preset feedback options | CP-RATING-M02 |

## Kafka channels (AsyncAPI)

| Exchange | Request topic → reply topic | CP role | CP service | SRS |
|---|---|---|---|---|
| Provider search | `rs.cp.pp.room-search.request` → `rs.pp.cp.room-search.reply` | sends | Discovery | CP-SEARCH-S01, S02, M01, M02 |
| Provider rooms / room price | `rs.cp.pp.provider-rooms.request` → `rs.pp.cp.provider-rooms.reply` | sends | Discovery, Commerce (checkout price) | CP-SEARCH-S03 |
| Booking quote | `rs.cp.pp.booking-quote.request` → `rs.pp.cp.booking-quote.reply` | sends | Commerce | CP-BOOK-S01 |
| Create reservation | `rs.cp.pp.booking-create.request` → `rs.pp.cp.booking-create.reply` | sends | Commerce | CP-BOOK-S01, S02, CP-MONEY-U01 |
| Status after timeout | `rs.cp.pp.booking-status.request` → `rs.pp.cp.booking-status.reply` | sends | Commerce | CP-MONEY-U02 |
| Customer cancellation | `rs.cp.pp.booking-cancel.request` → `rs.pp.cp.booking-cancel.reply` | sends | Commerce | CP-MONEY-M03, U03 |
| Booking outcome | `rs.pp.cp.booking-outcome` (event) | consumes | Commerce (+ Reviews eligibility) | CP-MONEY-S01, M02, U02 |
| Payment settlement | `rs.cp.pp.payment-settlement` (event) | publishes | Commerce | CP-MONEY-U04 |
| Rating statistics | `rs.pp.cp.rating-statistics.request` → `rs.cp.pp.rating-statistics.reply` | answers | Reviews | CP-RATING-M03, U01, U02 |
| Event suggestions | `rs.cp.pp.event-suggestion.request` → `rs.pp.cp.event-suggestion.reply` | sends, owns topics | Regional Engagement | CP-EVENT-M02, U01–U03 |
| PMS ratings request/reply (published baseline) | `pms.ratings.request` → `pms.ratings.reply` | sends and answers | Reviews | BE-U09 |

The full rules are in the integration matrix. In short:
- **Headers:** every request carries `correlationId`, `idempotencyKey`, `replyTo` and `sentAt`.
- **Timeouts:** queries time out after 2 s and booking commands after 10 s.
- **Retries:** up to 3 resends with the same keys and backoff, then `.dlq` (INT-U02, INT-U03).
- **Ordering and duplicates:** consumers dedupe on `eventId`. Booking messages are keyed by `orderId`, and CP ignores an older `revision`.

### Ratings across portal boundaries

- The authenticated `/reviews` and `/reviews/{reviewId}` read routes are for a customer’s own reviews. The CP that verifies the stay and accepts the review keeps the canonical record. Do not reuse those routes as a partner review-text feed. No M1 cross-squad review-text route is agreed here. If a CP screen needs it, agree the screen, authorization, and allowed fields with both squads first.
- The same-squad PP rating-statistics request/reply tracked by [Customer #29](https://github.com/ISYS3462-Squad10HN/customer/issues/29) is separate from cross-squad ratings. It does not approve a cross-squad feed.
- The [proposed PMS-API-16](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/c8b51d97e229ce7b3f9802aa4db662757691d588/technical-documents/pms-contract/03-provider-portal-operations.md#11-pms-api-16-partner-rating-summary-one-way) is a one-way aggregate snapshot on `pms.rating.snapshot`, not an alias of `pms.ratings.request`/`reply`. The PP receives the proposed provider/partner aggregate (count and average), not individual review text or customer identity. Edits and archives affect the aggregate; missing or unavailable data is not a verified zero. This proposal is not a new endpoint or a joint contract approval.
- **M1 design fixture for out-of-order snapshots (proposed, not a runtime test):** for one `(providerId, partnerSquadCode)` pair, apply the archive snapshot at `2026-12-01T14:01:00Z` with `reviewCount: 0` and `overallAverage: null`. Then deliver the earlier snapshot at `2026-12-01T14:00:00Z` with `reviewCount: 1` and `overallAverage: 4.0`. Keep the newer snapshot by `asOf` and do not restore the old figures. An outage produces no snapshot and cannot create a verified zero.

## Published contract and design differences

This table compares the published contract at `33a8a90` with the [CP design in PR #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42). [Contract PR #3](https://github.com/ISYS3462-Squad10HN/api-contract/pull/3) records the payment decision in the integration matrix. [Contract issue #1](https://github.com/ISYS3462-Squad10HN/customer/issues/1) tracks the wire changes.

| # | Topic | Contract `33a8a90` | CP design | Interface difference |
|---|---|---|---|---|
| 1 | Refund authority | Status identifies terminal rejection by order ID. Booking outcomes and settlement currently require a booking ID. | PP authorises the release or refund. CP refunds the original charge and reverses any eligible transfer. | The design requires `paymentActionId` and supports terminal rejection before a booking ID exists. |
| 2 | Settlement result | `PaymentSettlementPayload` has `action`, `result`, `amountUsd` and `providerReference`. | CP reports customer refund and provider recovery as separate results. | The design uses pending and final states and a monotonic `settlementRevision` for both results. |
| 3 | Revision on create | Status replies and outcomes include a `revision`. | CP applies a consistent version across create replies, status and outcomes. | The create reply schema omits the revision. |
| 4 | Pre-payment price | `provider-rooms` returns the nightly price and discount policy. Create can reject with `ERR_PRICE_MISMATCH`. | PP returns the final total and applied discount for the requested stay and quantity before CP charges. | The design requires a pricing response that carries the total and currency and supports a quote expiry. |
| 5 | Example data | Examples use Vietnam (Saigon, `VN`, Hùng King's Temple Festival). | Squad 10 serves **Japan and South Korea**, with Tokyo and Seoul as demo locations. | The examples are illustrative fixtures. |
| 6 | PMS scope | The published interface includes the `pms.ratings.*` request/reply topics. | CP discovers partner listings and participates in booking through PMS. The proposed provider-facing rating snapshot is distinct from the published request/reply interface. | Track shared discovery, booking, and rating design in [Customer #31](https://github.com/ISYS3462-Squad10HN/customer/issues/31) and [the Squad 10 proposal](https://github.com/ISYS3462-Squad10HN/api-contract/pull/9); neither is joint sign-off. |
| 7 | Service directories | The schemas identify the five CP service responsibilities. | The bootstrap maps them to the directories above and places gateway and registry under `infra/`. | The directory layout does not change the wire interface. |

Published contract rules and search freshness:
- PP caps cached search results at 120 s and invalidates on room or catalogue changes. CP combines identical in-flight requests and only caches pages when source expiry and invalidation are available.
- Kafka deadlines, retry count and DLQ.
- The event-suggestion cutoff: start date − 2 months − 1 day; the 12 Apr 2027 event gives 11 Feb 2027.
- Topic names and directions.
- Rating statistics on demand.
- SSE for live notifications.

## Viewing and checking the contract

```powershell
npx @redocly/cli preview-docs "API contracts/customer-portal.openapi.yaml"
npx @asyncapi/cli start studio --file "API contracts/customer-provider.asyncapi.yaml"
npx @redocly/cli lint "API contracts/customer-portal.openapi.yaml"
npx @asyncapi/cli validate "API contracts/customer-provider.asyncapi.yaml"
```

Run these from a clone of `api-contract`. Redocly reports two expected warnings: there is no licence field, and the SSO redirect returns 302.

For current revisions, owner boundaries and replay steps, see [M2 partner acceptance](M2-Partner-Acceptance.md).
