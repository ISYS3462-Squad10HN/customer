# Testing PMS booking verification

The existing demo controller behavior is unchanged. The additional Testing
verification profiles are optional and off by default. They admit PMS API
verification with a valid customer session and the private Commerce hop, but
do not identify synthetic accounts or establish fixture isolation. They are
not a general customer-facing booking route or evidence of live PMS acceptance.

## Scope and approval for isolated fixture verification

Source approval and signed image delivery do not authorize activation. Obtain
separate approval from the Testing environment owner for an isolated synthetic
fixture window. Confirm exclusive fixture responders and synthetic accounts
and data; do not overlap a paired or live partner window. Keep the profiles off
if isolation or scope cannot be verified. The proposed shared return origins
and real owner registrations remain separate decisions.

1. Obtain independent source approval and deploy signed Commerce, gateway and
   Discovery images from main through the normal Testing controller. The
   provider fixture uses the Discovery image. Verify it includes the
   owner-specific PMS payment URLs.
2. Confirm that the Testing PP and PMS fixtures and Commerce Kafka links are
   enabled, the isolated Commerce database is migrated, and
   `COMMERCE_PMS_RETURN_ORIGIN` is the HTTPS Testing portal origin.
3. If the isolated window is separately approved, use the reviewed Testing
   release procedure. Do not treat source approval as authority to modify the
   protected environment or enable an unreviewed route.
4. Sign in with the isolated synthetic account. Search a dated PMS city and
   open a listed room. Use its returned provider, room and city identifiers
   and source squad in `POST /api/demo/partner` with a unique
   `Idempotency-Key` and synthetic guest details. Read the order until
   `QUOTED`, confirm the USD price and replay the same key. The same order
   must be returned.
5. Verify that the payment handoff reports the correct owner and a synthetic
   fixture-only URL. Do not open that URL or submit any payment. The fixture's
   synthetic return, confirmation and cancellation status are local evidence
   only; they do not prove an actual owner-created session or payment.
6. Sign out and confirm that anonymous, forged and revoked sessions cannot
   access the routes. Record only synthetic status and timing evidence.

The API is a Testing verification path. A general customer-facing PMS booking
journey and real partner connectivity remain separately gated under #203 and
#76. Event-to-Notification delivery requires the independently owned bindings
under #105 and #281. The synthetic Kafka exchange alone does not prove
customer-visible suggestion delivery.

## Rollback

Remove `testing-partner` from the gateway and `commerce-testing-partner`
from Commerce, and recreate only those services with the verified image
overlay. Restore the previous signed Discovery image if the provider fixture
must also be rolled back. Preserve the Commerce orders and outbox so in-flight
fixture messages can be reconciled. Do not change Production or broker ACLs.
