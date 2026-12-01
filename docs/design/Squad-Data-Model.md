# RoomScanner squad conceptual data model

This model describes the logical records that connect Customer Portal (CP) and Provider Portal (PP). Each portal owns its physical storage. Cross-portal references follow the shared API contract. The [squad model and refund-ownership review](https://github.com/ISYS3462-Group10HN/api-contract/pull/3) and the [AsyncAPI proposal](https://github.com/ISYS3462-Group10HN/api-contract/pull/6) record the partner decisions and proposed wire fields.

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

Logical relationships across subsystem boundaries use shared identifiers. The optional CP order-to-PP reservation relationship represents pending creation or rejection. The model records one review per eligible stay and one active PMS subscription per provider. The shared listing represents the subsystem boundary. The separate two-squad PMS contract governs cross-squad listing identifiers and exchanges.

| Record, owner | Identifiers and conditions | Cross-boundary use |
|---|---|---|
| CP Customer, Identity | customer ID, selected residence, status, authenticated identity | Give PP only agreed booking identity and contact scope. Check SSO and local rules in CP. |
| CP Premium Period, Commerce | membership ID, customer ID, valid window, payment reference | Eligibility snapshot at booking and entitlement check for events. |
| CP Order and Payment, Commerce | order ID, customer ID, listing reference, partner booking ID when known, amount, currency, revision | Stable order ID for retries. CP records customer refund and original-transfer reversal steps separately under the PP action ID. |
| PP Provider, Branch, Room Listing | provider ID, branch ID, listing ID, address, country and market code, category, room type, price, quantity, amenities, archive status | PP resolves the branch's market and returns public display data, available quantities and source revision according to the contract. |
| PP Discount Policy | policy ID, provider ID, rule and active status | PP applies the policy and returns the final total and discount for the selected stay and quantity. CP charges that total and records the pricing snapshot. |
| PP Reservation | booking ID, listing ID, CP order ID, dates, quantities, party counts, decision and revision | PP returns accepted/rejected/pending/confirmed/cancelled outcomes and eligibility. Reservation and payment statuses remain separate. PP records the reported provider recovery status; CP owns follow-up on unresolved or failed recovery. |
| CP Review, Reviews | review ID, provider ID, PP stay reference, customer ID, active/archive state | Partner sees authorised aggregates and permitted review fields, with no unsolicited rating push. |
| CP Event and Favourite, Regional Engagement | event and favourite IDs, country and market code, dates, customer ID, revision | PP receives the event market and replies with qualifying providers. CP uses the same market in the search link. |
| PP PMS Subscription and shared listing | subscription, provider and origin listing IDs, active period, external source, country and market code | Associate records with originating squad. Validate authorisation and source-of-truth ownership before reading or booking cross-squad listings. |


### Cross-squad boundary under review

For the proposed M1 flow, Discovery contacts PMS directly for a cross-squad market. The owning portal remains authoritative for its listing, current availability and quote. Provider PMS subscription determines cross-platform publication and access; customer Premium membership is a separate Customer Portal entitlement.

A room link retains the selected market and the original provider and room identifiers. A cached listing does not prove that the provider is still entitled to share it. Rating Sharing ownership and permitted fields, booking outcomes and the final cross-squad payloads remain open under [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

Each portal treats partner-issued IDs as opaque. The shared contract defines the exchange payloads for inventory reservation, settlement reporting and rating eligibility.
