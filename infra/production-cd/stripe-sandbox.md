# Production Stripe sandbox

This opt-in path is for #508. It keeps Stripe in test mode, uses the existing
restricted outbound relay and exposes only the signed
`POST /api/webhooks/payments/stripe` callback through the existing ingress.
The Commerce profile also enables authenticated checkout routes. It does not
enable partner fixtures, payout setup, demo routes or live Stripe keys.

Production partner connectivity and the non-demo PMS customer journey remain
separately gated under #76 and #203. A Premium purchase exercises Stripe
checkout and signed confirmation without inventing a Production provider.
Room booking requires an independently approved partner connection.

## Before applying

1. Follow [the Production bootstrap and release gate](../../scripts/release/PRODUCTION-BOOTSTRAP.md)
   and #207. Obtain independent approval for the exact signed Identity,
   Commerce, gateway and web releases and their dependency and smoke scopes. Keep
   automatic delivery disabled. Stage the reviewed release script and overlay
   through the approved operator path.
2. Verify the two guest identities, the existing restricted Stripe relay and
   the private subnets 172.31.251.0/29 and 172.31.252.0/29. Back up the affected databases and
   record the current release digests, configuration and rollback plan.
   Stop on an unexpected existing schema. Apply the reviewed Identity directory
   V1-V3 and shard V1-V8 to the dedicated `identity_sandbox`,
   `identity_sandbox_a` and `identity_sandbox_b` databases. Apply Commerce
   V1-V20 to `commerce_sandbox` in numeric order as its owner. Create separate
   `identity_sandbox` and `commerce_sandbox` roles with independent random
   passwords, and revoke public database access. Preserve existing
   data and reconcile migration history before any partial installation.
3. On each backend, create the dedicated `rs508-prod-mail` system user with
   no login. Install the reviewed sink, readiness script, units and nft file
   from this revision at the paths in the units. Create a private CA and a
   server certificate with IP SAN 172.31.251.1. Store the key root-only in
   `/etc/roomscanner-production/rs508-prod-mail`. Add only the CA to a copy of
   the deployed Identity JVM truststore, export PKCS12 as `ca.p12` with public
   password `changeit`, root ownership and mode 0644. Keep the CA private key
   off the guest. Install the same four comma-separated random sandbox addresses
   as a root-only 0600 `recipients` file and in the protected Identity
   configuration. The truststore and all parent directories must be
   root-controlled and not writable by other users. Make the directory
   traversable with mode 0755 and keep `server.key` at 0600. Install the reviewed
   `sandbox-mail-ready.py` at `/usr/local/libexec/rs508-prod-mail-ready.py`
   with root ownership and mode 0644.
4. In each operator-owned mode-0600 `.env.vm`, set
   `ROOMSCANNER_STRIPE_SANDBOX_ENABLED=true` on backend A, backend B and
   infrastructure only. Keep `ROOMSCANNER_SANDBOX_MAIL_ENABLED=false` and
   registration and sign-in disabled initially. Set the Identity sealing and
   access keys, a distinct 32-byte hex `ROOMSCANNER_SANDBOX_REGISTRATION_KEY`,
   four distinct random `roomscanner-508-<32 hex>@example.invalid` addresses in `ROOMSCANNER_SANDBOX_EMAILS`,
   the Identity sandbox database password and the directory and shard JDBC
   URLs on both backends. Set the Commerce sandbox database URL and password
   on backend A only.
   Configure the distinct gateway credential on Commerce and the gateway, the
   gateway's read-only Redis credential, and the private Identity Redis host.
   Only backend A receives `STRIPE_SECRET_KEY`, `STRIPE_PUBLISHABLE_KEY` and
   `COMMERCE_WEBHOOK_SECRET`. Use the Production test destination's signing
   secret and test-mode keys. Keep the canonical normal Premium checkout origin
   (`COMMERCE_PREMIUM_CHECKOUT_ORIGIN`) blank until the operator confirms this
   environment's HTTPS portal origin; then set that exact origin on backend A.
   Keep `COMMERCE_CHECKOUT_ENABLED=false` until ready to admit checkout. Never
   print rendered Compose configuration or credentials. Prepare the Production
   Stripe test destination with delivery disabled until the route is ready.
5. Enable the reviewed Redis gateway ACL on backend A during an approved
   maintenance window. The ACL permits only revocation lookups. Preserve the
   Redis volume and Identity credential. Do not recreate unrelated stores.
6. On backend A, create the dedicated internal bridge named
   `roomscanner-prod-stripe` with subnet 172.31.252.0/29, gateway
   172.31.252.1 and bridge name `br-rs508-stripe`. Label it
   `io.roomscanner.scope=production-stripe-sandbox`. Verify it has no
   other members. Install the reviewed Stripe relay, readiness helper, units
   and firewall at the paths in the units. The private `relay.env` contains
   the existing authorized interface and IPv6 source and target as
   `STRIPE_RELAY_INTERFACE`, `STRIPE_RELAY_SOURCE` and
   `STRIPE_RELAY_TARGET`. Install `sandbox-stripe-relay.py` as
   `/usr/local/libexec/rs508-prod-stripe.py` and
   `sandbox-stripe-ready.py` as
   `/usr/local/libexec/rs508-prod-stripe-ready.py`, both root-owned with mode
   0644. Retain the existing outbound restriction to the
   NAS relay on TCP 8443. Start the scoped firewall and socket. Run the
   readiness helper as the deploy operator. Retire the old dedicated socket
   and its specific ingress rule only after verifying the new path.

## Activate and verify

1. With the mail flag still false, deploy the approved Identity release on
   each backend. The overlay joins only Identity to the private mail bridge.
   Start the firewall unit, then the sink unit, after the network exists.
   Run `/usr/bin/python3 -IB /usr/local/libexec/rs508-prod-mail-ready.py`
   as root on each host. It checks the network, root-owned truststore, active
   units, Identity's expected JVM truststore settings, and that the mounted
   PKCS12 is readable by the non-root JVM, matches the host file byte for byte,
   and contains the exact private CA as a trusted certificate entry. It then
   verifies STARTTLS against that CA and rejection of another recipient.
   Before enabling mail, preflight rechecks the same truststore and readiness
   proof. Stop on failure.
2. Before enabling Identity's profile, deploy the approved gateway release
   containing [#527](https://github.com/ISYS3462-Squad10HN/customer/pull/527)
   through #207. Verify the approved ingress peer configuration
   (`GATEWAY_TRUSTED_PEERS`) and signed-in customer limits under #84. Keep the
   profile off until the gateway checks and #102/#97 Testing acceptance meet the
   [Identity profile prerequisites](../../services/identity-service/README.md).
3. Enable the mail flag, Identity registration, sign-in and profile on both
   backends through the approved release path. Registration and activation mail
   are restricted to the four configured synthetic addresses. Password-reset
   mail and SSO remain disabled. The isolated sink keeps one private activation
   token per address for 15 minutes and cannot relay mail.
4. Deploy the approved Commerce and web releases. Verify the existing
   ingress returns 401 for a request with an invalid `Stripe-Signature` at the exact webhook path,
   and no new public route or Cloudflare access exception was added.
   Configure the Stripe **test-mode** destination for
   `payment_intent.succeeded` at that path. Check its signing secret matches
   the protected Commerce setting. Keep live mode disabled.
5. Register and activate only the synthetic accounts, one per Production host.
   Keep each host's smoke credentials private. The sink names each activation
   record with the SHA-256 of its address. Supply the operator key
   in `X-RoomScanner-Sandbox` on registration or resend requests over the
   private operator connection. Never log the key or activation token.
   Sign in through the portal, open Premium
   checkout, use a Stripe test card, and verify the signed webhook, active
   membership and order state. Repeat the same idempotency key and confirm
   there is one payment. Record sanitized evidence, including the Stripe
   test-mode event and delivery result, under #508 and #207.

To roll back, set `COMMERCE_CHECKOUT_ENABLED=false` and deploy the approved
Commerce configuration first. Keep the same database, Stripe account
and signed callback handler until all started payments and obligations are
reconciled. Follow the approved rollback for each component. Disable sandbox
mail and registration before stopping its sink and firewall. Preserve account,
payment, database and release records. Do not switch to live keys or remove
the relay while reconciliation remains outstanding.

## End the temporary sandbox

After #508's signed sandbox evidence is accepted and outstanding sandbox
payments are reconciled, record the separate return to normal Identity under
[#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207) and
[#110](https://github.com/ISYS3462-Squad10HN/customer/issues/110), reviewed
with Phong before ordinary registration is enabled. Use the approved component
transition to restore the normal Identity profile and the previously recorded
normal directory/shard database configuration on both backends. Preserve both
normal and sandbox data and release records; do not copy synthetic accounts
into the normal databases. Verify the restored Identity baseline and the
authenticated local and public journeys required by #207. Ordinary registration,
profile and password reset remain subject to #110's separate Identity owner
review and acceptance; Google sign-in remains subject to
[#20](https://github.com/ISYS3462-Squad10HN/customer/issues/20).
This is a restoration checkpoint, not authorization to activate those features.

Run the offline checks with `python3 -B infra/production-cd/test_sandbox_mail.py`,
`python3 -B infra/production-cd/test_sandbox_stripe.py`,
`node --test scripts/ci/production-sandbox.test.mjs` and
`bash scripts/release/deploy.test.sh`. They do not prove live Stripe delivery.
