# RoomScanner squad conceptual data model

**Review candidate.** This is a proposed shared model derived from both SRS documents and the contract draft. Provider Portal must reconcile this with its physical model before both teams include the same agreed version in their submission folders.

```mermaid
erDiagram
  CUSTOMER ||--o{ CP_ORDER : places
  CUSTOMER ||--o{ CP_PREMIUM_PERIOD : activates
  CUSTOMER ||--o{ CP_REVIEW : writes
  CUSTOMER ||--o{ CP_EVENT_FAVORITE : saves
  CP_EVENT ||--o{ CP_EVENT_FAVORITE : targets
  CP_ORDER ||--o{ CP_PAYMENT_STEP : records
  PROVIDER ||--o{ PP_BRANCH : operates
  PP_BRANCH ||--o{ PP_ROOM_LISTING : offers
  PP_DISCOUNT_POLICY o|--o{ PP_ROOM_LISTING : applies_to
  PP_ROOM_LISTING ||--o{ PP_RESERVATION : reserves
  CP_ORDER ||--o| PP_RESERVATION : correlates_to
  PROVIDER ||--o{ CP_REVIEW : receives
  PP_RESERVATION ||--o| CP_REVIEW : authorizes
  PROVIDER ||--o| PP_PMS_SUBSCRIPTION : holds
  PP_ROOM_LISTING ||--o| PMS_SHARED_LISTING : publishes
```

Logical relationships across subsystem boundaries use agreed identifiers rather than database foreign keys. The optional CP order-to-PP reservation relationship represents pending creation or rejection. One review per eligible stay matches the CP baseline. One active PMS subscription per provider reflects the current contract model. Subscription history and cross-squad listing cardinality remain subject to partner review.

| Record, owner | Identifiers and conditions | Cross-boundary use |
|---|---|---|
| CP Customer, Identity | customer ID, selected residence, status, authenticated identity | Give PP only agreed booking identity and contact scope. Check SSO and local rules in CP. |
| CP Premium Period, Commerce | membership ID, customer ID, valid window, payment reference | Eligibility snapshot at booking and entitlement check for events. |
| CP Order and Payment, Commerce | order ID, customer ID, listing reference, partner booking ID when known, amount, currency, revision | Stable order ID for retries. CP records customer refund and original-transfer reversal steps separately under the PP action ID. |
| PP Provider, Branch, Room Listing | provider ID, branch ID, listing ID, address, category, room type, price, quantity, amenities, archive status | PP returns public display data, available quantities and source revision according to the contract. |
| PP Discount Policy | policy ID, provider ID, rule and active status | Selected room policy is authoritative at PP. CP applies it to eligible checkout and records the applied snapshot. |
| PP Reservation | booking ID, listing ID, CP order ID, dates, quantities, party counts, decision and revision | PP returns accepted/rejected/pending/confirmed/cancelled outcomes and eligibility. Reservation and payment statuses remain separate. PP records the reported provider recovery status and owns follow-up on unresolved or failed recovery. |
| CP Review, Reviews | review ID, provider ID, PP stay reference, customer ID, active/archive state | Partner sees authorised aggregates and permitted review fields, with no unsolicited rating push. |
| CP Event and Favourite, Regional Engagement | event and favourite IDs, city/country code, dates, customer ID, revision | PP receives the minimum event/city context and replies with qualifying providers. |
| PP PMS Subscription and shared listing | subscription, provider and origin listing IDs, active period, external source | Associate records with originating squad. Validate authorisation and source-of-truth ownership before reading or booking cross-squad listings. |

The model treats a partner ID as opaque until both teams agree its format. Validate the invariants for inventory reservation, settlement reporting and rating eligibility with Provider Portal. Record decisions in the shared contract and use a versioned copy of this model in both team folders after review.
