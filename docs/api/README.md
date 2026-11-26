# Customer Portal API

This page maps the squad API contract onto the Customer Portal (CP) services. It also lists where the contract and the CP design in this repository still disagree.

**The contract is the source of truth.** Payloads are not copied here, so they cannot drift. Change payloads in [`ISYS3462-Group10HN/api-contract`](https://github.com/ISYS3462-Group10HN/api-contract) and update this page afterwards (TW-S06).

| Contract file | What it defines | Pinned version |
|---|---|---|
| [`customer-portal.openapi.yaml`](https://github.com/ISYS3462-Group10HN/api-contract/blob/33a8a900b74683998b40e4f7a44593baaf496880/API%20contracts/customer-portal.openapi.yaml) | Browser → CP gateway REST API. OpenAPI 3.1.0, v1.0.0, 40 operations, 53 schemas | `33a8a90` (2026-11-23) |
| [`customer-provider.asyncapi.yaml`](https://github.com/ISYS3462-Group10HN/api-contract/blob/33a8a900b74683998b40e4f7a44593baaf496880/API%20contracts/customer-provider.asyncapi.yaml) | CP ↔ Provider Portal (PP) and PMS Kafka topics. AsyncAPI 3.0.0, v1.0.0, 18 channels | `33a8a90` |
| [`integration-matrix.md`](https://github.com/ISYS3462-Group10HN/api-contract/blob/33a8a900b74683998b40e4f7a44593baaf496880/API%20contracts/integration-matrix.md) | Data ownership, request/reply rules, booking and money flow, mock fallback | `33a8a90` |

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
| POST | `/auth/password-resets` | 🔓 | Send reset email (also clears lockout) | CP-LOGIN-M02 |
| POST | `/auth/password-resets/confirm` | 🔓 | Set new password with emailed token | CP-LOGIN-M02 |
| GET | `/auth/sso/{provider}/authorization` | 🔓 | Redirect to SSO provider (302) | CP-REG-U01, CP-LOGIN-U01 |
| GET | `/auth/sso/{provider}/callback` | 🔓 | Finish SSO, return JWE or missing fields | CP-REG-U02, CP-LOGIN-U01, U02 |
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
| Create reservation | `rs.cp.pp.booking-create.request` → `rs.pp.cp.booking-create.reply` | sends | Commerce | CP-BOOK-S01, S02, CP-MONEY-U01 |
| Status after timeout | `rs.cp.pp.booking-status.request` → `rs.pp.cp.booking-status.reply` | sends | Commerce | CP-MONEY-U02 |
| Customer cancellation | `rs.cp.pp.booking-cancel.request` → `rs.pp.cp.booking-cancel.reply` | sends | Commerce | CP-MONEY-M03, U03 |
| Booking outcome | `rs.pp.cp.booking-outcome` (event) | consumes | Commerce (+ Reviews eligibility) | CP-MONEY-S01, M02, U02 |
| Payment settlement | `rs.cp.pp.payment-settlement` (event) | publishes | Commerce | CP-MONEY-U04 |
| Rating statistics | `rs.pp.cp.rating-statistics.request` → `rs.cp.pp.rating-statistics.reply` | answers | Reviews | CP-RATING-M03, U01, U02 |
| Event suggestions | `rs.cp.pp.event-suggestion.request` → `rs.pp.cp.event-suggestion.reply` | sends, owns topics | Regional Engagement | CP-EVENT-M02, U01–U03 |
| PMS rating summaries | `pms.ratings.request` → `pms.ratings.reply` | sends and answers | Reviews | BE-U09 |

The full rules are in the integration matrix. In short:
- **Headers:** every request carries `correlationId`, `idempotencyKey`, `replyTo` and `sentAt`.
- **Timeouts:** queries time out after 2 s and booking commands after 10 s.
- **Retries:** up to 3 resends with the same keys and backoff, then `.dlq` (INT-U02, INT-U03).
- **Ordering and duplicates:** consumers dedupe on `eventId`. Booking messages are keyed by `orderId`, and CP ignores an older `revision`.

## Gaps between the contract and the CP design

This table compares the published contract at `33a8a90` with the design update under review in [CP PR #42](https://github.com/ISYS3462-Group10HN/customer/pull/42). [Contract PR #3](https://github.com/ISYS3462-Group10HN/api-contract/pull/3) records the payment decision in the integration matrix. Track wire changes under [#1](https://github.com/ISYS3462-Group10HN/customer/issues/1).

| # | Topic | Contract `33a8a90` | CP design | Action |
|---|---|---|---|---|
| 1 | Refund authority | Status identifies terminal rejection by order ID. Booking outcomes and settlement currently require a booking ID. | PP authorises the release or refund. CP refunds the original charge and reverses any eligible transfer. | Carry `paymentActionId` and support terminal rejection before a booking ID exists. Verify the applicable payment evidence against the amended SRS. |
| 2 | Settlement result | `PaymentSettlementPayload` has `action`, `result`, `amountUsd`, `providerReference` | Reports customer refund and provider recovery separately and versions the settlement snapshot. | Agree the pending and final states, recovery result and monotonic `settlementRevision` in AsyncAPI. |
| 3 | Revision on create | `BookingCreateReplyPayload` has no `revision`; only status and outcome carry one | Monotonic revision across create, status and outcome (blocking item in [M1 review](../design/M1-Review-2026-11-24.md)) | Add `revision` to the create reply |
| 4 | Pre-payment price | `provider-rooms` returns the nightly price and discount policy. Create can reject with `ERR_PRICE_MISMATCH`. | PP returns the final total and applied discount for the requested stay and quantity before CP charges. | Agree the pricing operation and typed amount, currency and expiry fields. |
| 5 | Example data | Examples use Vietnam (Saigon, `VN`, Hung King's Temple Festival) | Squad 10 serves **Japan and South Korea**; tests use Tokyo/Seoul fixtures | Update contract examples (resolves contract open question 5) |
| 6 | PMS scope | Only `pms.ratings.*` | PMS discovery and booking paths are still under discussion | Publish the two-squad PMS contract ([#31](https://github.com/ISYS3462-Group10HN/customer/issues/31)) |
| 7 | Service directories | Five services (Identity, Discovery, Commerce, Engagement, Reviews) | The proposed bootstrap has all five service directories and moves gateway and registry under `infra/`. | Recheck the table after the design and bootstrap changes merge ([#5](https://github.com/ISYS3462-Group10HN/customer/issues/5)). |

Both sides already agree on these:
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
