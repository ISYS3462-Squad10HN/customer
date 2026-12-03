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
| CP Order and Payment, Commerce | order ID, customer ID, listing reference, partner booking ID when known, amount, currency, revision | Stable order ID for correlation. The local CP–PP flow records refunds and any original-transfer reversal separately under the PP action ID. PMS bookings follow the separate payment rules below. |
| PP Provider, Branch, Room Listing | provider ID, branch ID, listing ID, address, country and market code, category, room type, price, quantity, amenities, archive status | PP resolves the branch's market and returns public display data, available quantities and source revision according to the contract. |
| PP Discount Policy | policy ID, provider ID, rule and active status | For the local flow, PP applies the policy and returns the total and discount for the selected stay and quantity. CP records the owner’s quote; a PMS quote follows the rules below. |
| PP Reservation | booking ID, listing ID, CP order ID, dates, quantities, party counts, decision and revision | PP returns accepted/rejected/pending/confirmed/cancelled outcomes and eligibility. Reservation and payment statuses remain separate. For local CP–PP payments, PP records the reported provider recovery status and CP owns follow-up on unresolved or failed recovery. |
| CP Review, Reviews | review ID, provider ID, PP stay reference, customer ID, active/archive state | Review text and author identity stay with the CP that verified the stay. Local PP statistics and the cross-squad PMS aggregate below are separate exchanges. |
| CP Event and Favourite, Regional Engagement | event and favourite IDs, country and market code, dates, customer ID, revision | PP receives the event market and replies with qualifying providers. CP uses the same market in the search link. |
| PP PMS Subscription and shared listing | subscription, provider and origin listing IDs, active period, external source, country and market code | Associate records with originating squad. Validate authorisation and source-of-truth ownership before reading or booking cross-squad listings. |

### Cross-squad boundary: PMS M1 baseline

The [2 December joint meeting](https://github.com/ISYS3462-Squad10HN/provider/issues/59) selected the [pinned two-squad PMS draft](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/00-index.md) as the M1 design baseline. It governs the cross-squad path below. The ERD shows logical relationships, not shared physical tables or proof that the integration runs. [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31) tracks the remaining open contract points.

- **Discovery and listing authority ([Search](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/01-search-operations.md)).** CP Discovery uses its own broker to query PMS Listing Search for the partner market, not the partner Provider Portal directly. The entitled owning PP publishes and withdraws its listings. PMS has a catalogue copy: listed counts and base prices are indicative, not availability or a quote for a stay. Preserve the selected market, source squad and the original provider and room IDs; the owner remains authoritative for availability and quote. Booking Relay checks current sharing entitlement for new quotes and bookings. Provider PMS subscription is separate from CP Premium; a PMS quote does not include the requesting customer’s Premium discount.
- **Booking identity and finality ([Booking](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/02-booking-operations.md), [Provider operations](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/03-provider-portal-operations.md)).** The requesting squad plus its `orderId` identifies the originating order. The owning PP issues `quoteId` for a quote; the quote does not allocate a booking key or hold inventory. Booking Relay issues `pmsBookingId` when it first reads an attempt to create, and the owning PP issues `bookingId` once a reservation exists. Keep the requesting order, owner quote, relay booking and owner booking references distinct. The requester can correlate an outcome by its order when no earlier answer arrived. The owning PP holds and confirms inventory; `OUTCOME_UNKNOWN`, a timeout or a bare owner miss/refusal after relay resend is not a terminal failure. Keep the order pending for authoritative reconciliation; do not create a second order or refund on that evidence.
- **Payment and data boundary ([Booking](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/02-booking-operations.md)).** The requesting CP captures its own payment against the owner’s quote before create. The owner records `PARTNER_COLLECTED`; it does not collect the payment, hold escrow, or receive the payment reference. The requesting CP refunds once per order after definitive failure or cancellation. Cross-squad settlement is separate from local payout or transfer reversal. Send only the guest contact, country of residence, stay and party fields allowed by the PMS contract, not customer ID or membership.
- **Ratings ([Search](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/01-search-operations.md), [Provider operations](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/feeb30d87d7943bafb6379cb48843a2f1c8f491c/technical-documents/pms-contract/03-provider-portal-operations.md)).** Individual review text stays with the CP that verified the stay. PMS Rating Sharing sends the owning PP a one-way provider/partner aggregate (`pms.rating.snapshot`); this is not the local PP lookup. An absent snapshot is not a verified zero. If a search result has no authoritative summary, do not present a placeholder zero as a verified review count.
