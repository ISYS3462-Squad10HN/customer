# Data model

Each Customer Portal service owns its PostgreSQL data (BE-U03). Cross-service and Provider Portal references use opaque IDs. The [squad integration model](Squad-Data-Model.md) describes partner-owned records. Monetary amounts use integer minor units and a currency code.

## Identity and Profile

The account directory is a small database that only maps identifiers to shards. Account data lives in two shard databases.

```mermaid
erDiagram
  ACCOUNT_ROUTE ||--|| CUSTOMER_ACCOUNT : "routes to by logical ID"
  LOGIN_IDENTIFIER }o--|| ACCOUNT_ROUTE : "resolves to"
  CUSTOMER_ACCOUNT ||--o| SSO_IDENTITY : "linked by"
  CUSTOMER_ACCOUNT ||--o{ ONE_TIME_TOKEN : "receives"
  CUSTOMER_ACCOUNT ||--o{ REFRESH_SESSION : "holds"
  CUSTOMER_ACCOUNT ||--o| AVATAR : "has"

  MIGRATION_JOURNAL {
    uuid migration_id PK
    uuid customer_id
    varchar source_shard
    varchar target_shard
    varchar phase
    int expected_routing_version
  }
  ACCOUNT_ROUTE {
    uuid customer_id PK
    varchar shard_id "A or B"
    int routing_version
    timestamptz moved_at
  }
  LOGIN_IDENTIFIER {
    varchar identifier_type PK "EMAIL, PHONE, SSO"
    varchar normalized_value PK "lowercase email, dial code + number, or issuer:subject"
    uuid customer_id FK
  }
  CUSTOMER_ACCOUNT {
    uuid customer_id PK
    varchar email UK "254 max"
    varchar dial_code
    varchar phone_number "unique in combination with dial_code"
    char2 country_of_residence "shard key"
    date birthday
    bytea passport_number_enc "nullable, encrypted"
    varchar password_hash "nullable, Argon2id, null for SSO"
    varchar auth_method "LOCAL, GOOGLE"
    varchar role "CUSTOMER, ADMIN"
    varchar status "PENDING_ACTIVATION, ACTIVE"
    timestamptz created_at
    int version "optimistic lock"
  }
  SSO_IDENTITY {
    varchar issuer PK
    varchar subject PK
    uuid customer_id FK
    varchar email_at_provider
  }
  ONE_TIME_TOKEN {
    varchar token_hash PK
    uuid customer_id FK
    varchar purpose "ACTIVATION, PASSWORD_RESET"
    timestamptz expires_at
    timestamptz used_at
  }
  REFRESH_SESSION {
    uuid session_id PK
    uuid customer_id FK
    varchar token_hash
    uuid family_id "reuse detection"
    timestamptz expires_at
    timestamptz revoked_at
  }
  AVATAR {
    uuid customer_id PK, FK
    varchar object_key
    int width "256"
    int height "256"
    int size_bytes
  }
```

Identity owns two Redis instances for the short-lived pieces. The dedicated session instance (CP-LOGIN-M04) holds revoked token IDs until expiry and the failed-login counter per account (five in 60 seconds, then a 15-minute lock). The gateway reads it through a read-only ACL user. The route instance maps a keyed hash of each email to its shard. Cache entries for every service are listed in the [C4 views](C4-Views.md#redis-cache-entries-be-m08).

### Account shard key

The proposed shard key is `country_of_residence`. Accounts with Japan (`JP`) as their residence go to shard A. Accounts with South Korea (`KR`) as their residence go to shard B. For other supported residence countries, a stable hash of the country code selects the shard. A profile change can move an account, while a customer can search and book rooms in either operating country.

Login never scans shards (CP-LOGIN-U03, U04). Email login reads the shard from Redis and falls back to the indexed `LOGIN_IDENTIFIER` table on a miss. Phone and SSO login use the same table.

When a profile edit changes the shard (CP-PROFILE-U02), Identity copies the whole account to the new shard inside a migration journal, checks the copy, switches `ACCOUNT_ROUTE` and increments `routing_version` in one transaction, clears the Redis entries, and then removes the old copy only once routing and reconciliation have been verified. If anything fails before the switch, the old route stays in use.

The directory enforces the identifier-to-route foreign key in its own database. Each account shard enforces local account foreign keys for SSO identities, one-time tokens, refresh sessions and avatar metadata. Directory-to-shard links are logical references.

## Commerce

```mermaid
erDiagram
  MEMBERSHIP }o--|| PAYMENT : "paid by"
  BOOKING_ORDER o|--o{ PAYMENT : "has attempts"
  BOOKING_ORDER ||--o{ CANCELLATION_REQUEST : "has"
  PAYMENT ||--o{ PAYMENT_STEP : "records"
  PAYMENT ||--o{ PROVIDER_EVENT : "updated by"

  MEMBERSHIP {
    uuid membership_id PK
    uuid customer_id "indexed"
    varchar tier "PREMIUM"
    timestamptz started_at
    timestamptz valid_until "started_at + 1 year"
    uuid payment_id FK
    timestamptz expiry_email_sent_at
  }
  BOOKING_ORDER {
    uuid order_id PK
    uuid customer_id "indexed"
    varchar listing_source "LOCAL_PP or PMS"
    varchar owner_squad_id "nullable until cross-squad contract is agreed"
    varchar pms_relay_ref "nullable, when supplied by PMS"
    varchar pp_booking_id "nullable until PP replies"
    varchar provider_id
    varchar provider_name
    varchar room_id
    varchar room_name
    date check_in_date
    date check_out_date
    int room_quantity
    int adults
    int children
    varchar membership_tier "at payment time"
    varchar discount_policy_id "nullable"
    varchar pp_quote_ref "when supplied by PP"
    timestamptz quote_expires_at "when supplied by PP"
    char currency_code
    bigint base_subtotal_minor
    bigint discount_minor
    bigint total_minor
    varchar status "AWAITING_PROVIDER ... CANCELLED_BY_PROVIDER"
    int outcome_revision
    date review_eligible_from "nullable, set by PP and separate from check-in"
    timestamptz created_at
  }
  PAYMENT {
    uuid payment_id PK
    uuid order_id FK "nullable for Premium"
    varchar purpose "BOOKING, PREMIUM"
    varchar idempotency_key UK
    varchar stripe_intent_id UK
    varchar status "AUTHORIZED ... REFUNDED"
    char currency_code
    bigint amount_minor
    timestamptz captured_at
  }
  PAYMENT_STEP {
    uuid step_id PK
    uuid payment_id FK
    varchar step "AUTHORIZE, CAPTURE, RELEASE, PAYOUT, REFUND, TRANSFER_REVERSAL"
    varchar action_id "stable deduplication key for partner action"
    varchar result "PENDING, SUCCEEDED, FAILED"
    bigint amount_minor
    varchar sandbox_reference
    varchar original_transfer_ref "nullable, for a reversal"
    varchar failure_code
    timestamptz occurred_at
  }
  PROVIDER_EVENT {
    varchar stripe_event_id PK "dedup"
    uuid payment_id FK
    varchar event_type
    timestamptz received_at
  }
  CANCELLATION_REQUEST {
    uuid request_id PK
    uuid order_id FK
    varchar reason
    varchar status "REQUESTED, ACCEPTED, REJECTED"
    timestamptz decided_at
  }
```
For a cross-squad order, CP retains its own `order_id` as the recovery key. `listing_source` and the proposed `owner_squad_id` identify the route to the owning portal. The provider, room and booking identifiers remain owner-issued opaque values. If PMS returns a relay reference, CP records it separately from both the local order ID and the owner's booking ID.

An acknowledgement that the request was accepted for processing does not by itself confirm a reservation. When the payment or booking
outcome is unknown, CP retains the order and reconciles the same request rather than creating another charge or booking. The PMS fields
and definitive owner responses remain subject to the agreement in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

The payment steps below describe the local CP–PP flow. For a cross-squad booking, the requesting CP collects the customer payment and refunds the original charge after a definitive failure or cancellation that authorises a refund. Cross-squad settlement is separate from the local provider transfer-reversal flow. Keep the CP order, owner quote and booking IDs, and any PMS relay reference distinct. An unknown outcome or a bare owner miss after a forwarded create remains pending; it does not by itself authorise a refund. The [pinned PMS draft](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract) is the M1 design baseline; outstanding joint decisions remain in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

Record amounts in the transaction currency's minor units. Each order may have multiple payment attempts. CP reconciles any unresolved attempt before allowing another. `PAYMENT_STEP` records each payment action (CP-MONEY-U04) with the latest result and reference. CP tracks a customer refund and provider transfer reversal as separate steps under the same PP action ID. CP deduplicates a reversal by action ID and original transfer reference, retaining its attempt and Stripe idempotency key for reconciliation. Provider recovery status remains separate from the customer refund status. CP owns recovery follow-up; PP only authorises the action. Quote expiry applies to a new reservation request. Once PP accepts the reservation, approval confirms the allocated inventory and an authorised cancellation releases it.

## Discovery

PP owns the catalogue, availability and prices, so Discovery stores no copy of them. Its own database (BE-U03) records only where each cross-squad listing came from, so a booking for a PMS listing reaches the squad and portal that own it.

```mermaid
erDiagram
  LISTING_SOURCE {
    varchar listing_ref PK "internal routing record identifier"
    varchar source "LOCAL_PP or PMS"
    varchar origin_squad "squad that published the listing"
    varchar origin_listing_id "ID inside the owning portal"
    varchar provider_id
    timestamptz last_seen_at "refreshed at most daily"
  }
```
### Listing identity and authority

`LISTING_SOURCE` is a routing aid, not the authority for whether a room is currently shared, available or bookable. A fresh room link must carry the selected city and the original owner-issued provider and room IDs so Discovery can resolve the owner without relying on a previous search or a cached listing row.

`listing_ref` identifies an internal Discovery record; it is not required in a browser link. The proposed browser link contains the selected `cityCode` and the original owner-issued `providerId` and `roomId`. The configured market route identifies the source even when there is no previous search and no `LISTING_SOURCE` row.

Where a source record is retained, `origin_listing_id` represents the owner-issued room or listing ID; `provider_id` remains the owner-issued provider ID. The contract must define the precise mapping and uniqueness scope before the record is implemented. A source record cannot establish current sharing entitlement or availability.

For the proposed M1 rehearsal, the validated market selects one source: local Provider Portal for Japan and South Korea, or PMS for Vietnam and Thailand. Cross-squad routing and the permitted wire fields remain subject to the separate agreement tracked in
[#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

Before a cross-squad booking, the owning portal must confirm that the listing is still shared and obtain current availability and an authoritative quote. A cached listing or a `last_seen_at` value does not extend the provider's PMS entitlement or authorise a booking. Preserve owner-issued IDs as opaque values; do not generate replacement IDs or infer the owner from an ID's format.

Discovery can store search pages in Redis for up to 60 seconds when the source supplies expiry and invalidation. The [C4 cache table](C4-Views.md#redis-cache-entries-be-m08) records the fallback. A listing row is inserted the first time a search returns it (`ON CONFLICT DO NOTHING`), and `last_seen_at` is refreshed at most once a day. Rows not seen for 30 days are deleted.

## Reviews

Reviews are sharded by `provider_id` hash across two databases, so a statistics request touches only the shards of the providers asked for (CP-RATING-U02). A small index database finds a customer's own reviews without scanning. Each shard indexes `(provider_id, created_at DESC)`, so the read-heavy provider review list is one index range scan on one shard. A read replica per shard is the next step if review reads outgrow the primary.

```mermaid
erDiagram
  REVIEW ||--o{ REVIEW_FEEDBACK : "selects"
  FEEDBACK_OPTION ||--o{ REVIEW_FEEDBACK : "chosen as"
  REVIEW_ELIGIBILITY ||--o| REVIEW : "allows"
  CUSTOMER_REVIEW_INDEX }o--|| REVIEW : "locates"

  REVIEW_ELIGIBILITY {
    uuid order_id PK
    uuid customer_id
    varchar provider_id
    date eligible_from "first day of stay"
    int reservation_revision "latest accepted PP revision"
    varchar status "ELIGIBLE, REVOKED"
  }
  REVIEW {
    uuid review_id PK
    uuid order_id UK "one review per stay"
    varchar provider_id "shard key"
    uuid customer_id
    smallint overall "1-5, entered on its own"
    smallint service "nullable 1-5"
    smallint friendliness "nullable 1-5"
    smallint room "nullable 1-5"
    text comment "1000 words max"
    timestamptz created_at
    timestamptz updated_at
  }
  REVIEW_FEEDBACK {
    uuid review_id PK
    varchar option_code PK
  }
  FEEDBACK_OPTION {
    varchar option_code PK
    varchar category "SERVICE, FRIENDLINESS, ROOM"
    varchar star_group "1_2_STARS, 3_STARS, 4_5_STARS"
    varchar label
  }
  REVIEW_ARCHIVE {
    uuid review_id PK
    uuid order_id
    varchar provider_id
    uuid customer_id
    jsonb snapshot "scores, feedback, comment"
    timestamptz archived_at
  }
  CUSTOMER_REVIEW_INDEX {
    uuid customer_id PK
    uuid review_id PK
    varchar shard_id
  }
```

Deleting a review copies it to `REVIEW_ARCHIVE` and removes it from `REVIEW` in one transaction on the same shard (CP-RATING-S04). Seed validation ensures exactly two options per category and star group in `FEEDBACK_OPTION`, and a trigger rejects a feedback code whose star group does not match the score.

Proposed eligibility rule for review: apply the latest confirmed reservation outcome and revoke eligibility on cancellation. Retain the cancellation revision so an older outcome cannot restore eligibility. Existing review and archive history stays available for audit, with visibility governed by the review policy.

## Regional Engagement

```mermaid
erDiagram
  REGIONAL_EVENT ||--o{ FAVORITE : "receives"
  FAVORITE ||--o| SUGGESTION_JOB : "schedules"
  FAVORITE ||--o{ NOTIFICATION : "produces"

  REGIONAL_EVENT {
    uuid event_id PK
    varchar name
    text description
    varchar city "market display name"
    char2 country
    varchar city_code "search catalogue key"
    varchar time_zone "IANA"
    date start_date
    date end_date
    int revision
    int schedule_version "changes for market, time zone, dates or cancellation"
    timestamptz deleted_at
  }
  FAVORITE {
    uuid favorite_id PK
    uuid customer_id "unique with event_id"
    uuid event_id FK
    varchar status "ACTIVE, REMOVED"
    timestamptz favorited_at
  }
  SUGGESTION_JOB {
    uuid favorite_id PK
    int schedule_version
    uuid correlation_id UK "current partner request"
    timestamptz due_at "indexed"
    varchar status "SCHEDULED, SENT, CANCELLED"
    timestamptz sent_at
  }
  NOTIFICATION {
    uuid notification_id PK
    uuid customer_id "indexed with created_at"
    varchar type
    varchar title
    jsonb body "event, top providers, search path"
    uuid source_message_id UK "dedup"
    timestamptz created_at
    timestamptz read_at
  }
  ENTITLEMENT {
    uuid customer_id PK
    varchar tier
    timestamptz valid_until
  }
```

`ENTITLEMENT` is the M1 design: a local copy built from Commerce membership events. In M2, Event keeps no copy, because a copy cannot prove that it is current. It asks Commerce over Kafka for each check ([Premium from Commerce](../../services/event-service/CONTEXT.md#premium-from-commerce-90-105)).

The proposed recipient check correlates the reply to the current job and compares its stored schedule version with the current event. Title and description edits use the normal revision and can preserve a valid reply. Changes to the event's market, dates or time zone supersede the current job. Cancellation or loss of eligibility suppresses delivery.

## Shared tables in every service

| Table | Key | Purpose |
|---|---|---|
| `outbox` | message_id | Outgoing Kafka messages written in the same transaction as the change |
| `inbox` | message_id | IDs of processed incoming messages, so repeats are skipped |
| `idempotency_record` | customer_id, operation, key | First result of a write call, returned on a retry |


## Model decisions to validate

- The identity directory keeps unique normalised email, phone and provider identifier keys. Authentication and personal data live in the selected shard. Directory and shard writes use a recoverable workflow with concurrent login routed through the canonical directory version. Migration also moves session and avatar metadata and handles token lifecycle.
- Search is a projection of PP data. Cache keys include country, market code, normalised filters, availability context and pagination cursor. The display cache cannot authorise a reservation or set its price.
- The Commerce owner links payments to one purpose-specific order or subscription. Persist transaction currency, amounts, partner quote or revision and state transitions. Use stable keys and confirm the true provider result before display. Unknown PP booking state remains pending reconciliation.
- The review eligibility snapshot is refreshed from PP evidence. Scores are independent, archived records are excluded from active statistics, and requests with no eligible entries return defined empty results. Define aggregation denominators in the contract and record agreement.
- Event delivery checks the active favourite, correlated job and schedule version. The notification inbox deduplicates by source message ID. Recipient eligibility is rechecked on delivery. Terminal status and timestamps support retry and audit. Entitlement is a versioned Commerce projection with validity checked in the relevant time zone.

Cross-subsystem candidate entities and references are in [Squad-Data-Model.md](Squad-Data-Model.md).

