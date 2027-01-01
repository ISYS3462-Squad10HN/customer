# Testing PMS booking verification

The existing PMS booking controller is available only with the explicit
`commerce-testing-partner` profile. The gateway's `testing-partner` profile
admits the listed PMS paths with a verified customer session and the private
Commerce hop credential. The profiles leave the simulated partner and the
Production defaults disabled.

## Enable on Testing

1. Obtain independent source approval and deploy signed Commerce, gateway and
   Discovery images from main through the normal Testing controller. The
   provider fixture uses the Discovery image. Verify it includes the
   owner-specific PMS payment URLs.
2. Confirm that the Testing PP and PMS fixtures and Commerce Kafka links are
   enabled, the isolated Commerce database is migrated, and
   `COMMERCE_PMS_RETURN_ORIGIN` is the HTTPS Testing portal origin.
3. In the protected Testing environment, append
   `commerce-testing-partner` to `TESTING_COMMERCE_PROFILES` and
   `testing-partner` to the gateway's `SPRING_PROFILES_ACTIVE`. Recreate only
   Commerce and the gateway with the verified image overlay. Keep the
   existing gateway credential and revoked-session checks.
4. Sign in with the isolated synthetic account. Search a dated PMS city and
   open a listed room. Use its returned provider, room and city identifiers
   and source squad in `POST /api/demo/partner` with a unique
   `Idempotency-Key` and synthetic guest details. Read the order until
   `QUOTED`, confirm the USD price and replay the same key. The same order
   must be returned.
5. Open the owner's payment page through
   `POST /api/demo/partner/{orderId}/payment`. The fixture returns a sandbox
   URL and simulates owner payment on the return. Do not submit payment to the
   external page. Call the payment-return route, read until `CONFIRMED`,
   then request cancellation and verify its final status.
6. Sign out and confirm that anonymous, forged and revoked sessions cannot
   access the routes. Record only synthetic status and timing evidence.

The API is a Testing verification path. A general customer-facing PMS booking
journey and real partner connectivity remain separately gated under #203 and
#76. Event-to-Notification delivery requires the independently owned bindings
under #105 and #281. The synthetic Kafka exchange alone does not prove
customer-visible suggestion delivery.

## Rollback

Remove the two Testing profiles and recreate only those services with the
verified image overlay. Restore the previous signed Discovery image if the
provider fixture must also be rolled back. Preserve the Commerce orders and outbox so in-flight
fixture messages can be reconciled. Do not change Production or broker ACLs.
