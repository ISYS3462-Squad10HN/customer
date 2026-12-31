# Commerce and Provider Portal over Kafka

Commerce asks the Provider Portal (PP) for prices, sends paid bookings and cancellations, and reports settlements over Kafka. The messages follow [the pinned contract](https://github.com/ISYS3462-Squad10HN/api-contract/blob/4beeeb8/API%20contracts/customer-provider.asyncapi.yaml), version 2.0.0-draft.1. This page covers how the link behaves, how to switch it on and how to check it.

## What is sent

| Exchange | Commerce writes | Commerce reads | If nothing comes back |
| --- | --- | --- | --- |
| Quote | `rs.cp.pp.booking-quote.request` | `rs.pp.cp.booking-quote.reply` | At most three identical sends, two seconds per attempt including producer acknowledgement, with short bounded backoff. The 8.5-second budget also includes the listing lookup; the browser waits ten seconds. A missed deadline returns unavailable and nothing is charged. |
| Create | `rs.cp.pp.booking-create.request` | `rs.pp.cp.booking-create.reply` | After ten seconds plus a backoff, Commerce checks the status, then resends the same message. It resends at most three times. |
| Status | `rs.cp.pp.booking-status.request` | `rs.pp.cp.booking-status.reply` | The next bounded create or cancel resend runs after two seconds; after exhaustion only reconciliation continues. |
| Cancel | `rs.cp.pp.booking-cancel.request` | `rs.pp.cp.booking-cancel.reply` | Same as create. It waits until the create is answered or has used its resends. `ACCEPTED` carries no refund decision, so the status check continues until the decision arrives. |
| Outcome | | `rs.pp.cp.booking-outcome` | A status check finds the decision if the create or cancel is still open. |
| Settlement | `rs.cp.pp.payment-settlement` | | It is sent again every 30 seconds until the broker accepts it. |

After the last resend, the first late check runs five minutes after the later of capture and quote expiry, then every five minutes. Only status checks run after the normal send budget is exhausted, including when PP answers `UNKNOWN`. Each durably claimed send counts against the limit: a lost acknowledgement does not prove the message was never accepted. Silence never cancels or refunds an order. Escalate to PP after exhaustion; any post-exhaustion create policy requires [explicit contract agreement](https://github.com/ISYS3462-Squad10HN/api-contract/issues/28#issuecomment-8010338298).

Every Commerce instance has its own quote-reply consumer group and must own all reply partitions and resolve their initial positions before sending. A rebalance, lost assignment, unresolved position or late response returns controlled unavailability. A quote reply must match the topic, key, correlation and uninterrupted assignment. The Provider dispatcher has its own fixed-delay scheduler; a blocked Kafka acknowledgement does not consume the local payment/settlement recovery worker. The dispatcher still sends the Provider command and settlement messages serially and the broker can delay both. Actual two-replica broker recovery remains an acceptance test.

Outbox rows hold the schedule, so a restart continues where it stopped. Two instances can run together because each row is claimed in the database. A repeated or older message changes nothing: a finished command ignores its replies, and an order accepts only a newer revision. A decision with a different amount or currency is refused.

A message Commerce cannot use goes to `<topic>.dlq` at once. While the database is down, the message is retried until it returns, and later messages on that partition wait. Any other failure is retried six times first. Nothing reads the dead-letter topics automatically. Fix the cause, then ask PP to send the outcome again or let the status check recover an open order.

### Payout accounts

A provider sets up its payouts in PP. PP asks Commerce for a setup link or the current state, and Commerce answers from Stripe. The messages are in [merged API Contract #52](https://github.com/ISYS3462-Squad10HN/api-contract/pull/52) at [`75c5bfd`](https://github.com/ISYS3462-Squad10HN/api-contract/commit/75c5bfdb28e735b63c9fe4f31101a60fb3b096dc). Contract CI passed; paired CP–PP runtime verification and activation remain open.

| Commerce reads | Commerce writes |
| --- | --- |
| `rs.pp.cp.payout-account.request` | `rs.cp.pp.payout-account.reply` |

- One provider has one Stripe account, and all its properties share it. Commerce saves it in `commerce_hotel_account`, where releases already look.
- If the local mapping is missing, Commerce searches all pages of both the open and closed Stripe account lists. It restores a unique match before checking the country. Only a confirmed miss starts the country check and, if supported, a new attempt in `commerce_payout_setup`. An unreadable list stops setup.
- A closed or restricted account stays linked. Status reports `RESTRICTED` and setup returns `ERR_PAYOUT_PROVIDER_UNAVAILABLE` without issuing a link or creating a replacement. Only an operator may change the mapping after the review under [#474](https://github.com/ISYS3462-Squad10HN/customer/issues/474). Keep the original account for past transfers and reversals.
- Before each release, Commerce reads the destination's current capabilities and payout schedule. Both transfers and bank payouts must be active and the schedule must be manual. A failed read or a missing capability or schedule leaves the transfer unsent. A retry checks again.
- If the answer is lost, the next request looks again and then repeats the same attempt. After 7 days Commerce creates nothing more. It logs `Payout account creation needs a manual check` with the provider ID, and every answer is `ERR_PAYOUT_PROVIDER_UNAVAILABLE`. A person then [resolves it](#resolve-an-unknown-creation).
- Several Stripe accounts for one provider are never chosen between. Setup answers `ERR_PAYOUT_PROVIDER_UNAVAILABLE` until a person adds the right one to `commerce_hotel_account`.
- The provider ID is the public UUID that PP sends in search, because bookings store that one. An account under a prefixed key would never be paid, so any other ID is dropped without an answer.
- Only one instance at a time opens a provider's account. Another one waits up to 5 seconds and then answers `ERR_PAYOUT_PROVIDER_UNAVAILABLE`.
- Stripe decides which countries can be paid, from the country of Commerce's own Stripe account. An Australian account cannot pay Japan or South Korea. See [the design](../docs/design/Payment-and-Refund-Flows.md#hotel-payout-accounts).
- Emails and setup links are never logged or stored, and an unusable request is dropped without a dead letter.

#### Resolve an unknown creation

One account list without a match does not prove that Stripe created nothing. Two people check the original attempt. Its Stripe idempotency key is `payout-account-` and then the `attempt` value of the provider's row in `commerce_payout_setup`.

1. In the Stripe sandbox, search every connected account, including restricted and rejected ones, for the provider ID in the metadata.
2. If exactly one account has it, add it to `commerce_hotel_account` and close the attempt as `LINKED`. If several have it, change nothing and escalate.
3. If none has it, open [Stripe's request log](https://docs.stripe.com/workbench/overview) and find every `POST` for a new account since `started_at`, including repeats with the same key. Close the attempt as `NOT_CREATED` only when one of these is true:
   - Each request with this key has a final error response that says Stripe refused it.
   - Stripe Support confirms in writing that this key created no account.
4. In every other case keep the hold. That includes a missing or incomplete log, a server error, a timeout or a request without a response.

Close it with [`close-payout-attempt.sql`](../services/commerce-service/src/main/resources/db/operations/close-payout-attempt.sql). It moves the attempt to `commerce_payout_setup_closed` with the outcome, both names, the time and the evidence, such as the Stripe request IDs. Write no email, bank detail or setup link there. It refuses an attempt younger than 7 days, `LINKED` without a linked account and `NOT_CREATED` with one. After `NOT_CREATED`, the provider's next request starts a new attempt with a new key. Never delete a row from either table by hand.

### A cancellation that never gets an answer

If PP leaves all four cancellation messages undecided and later still reports the booking as active, Commerce does not ask again. The order stays in "cancellation requested", and any payment release waits. Commerce logs `still has no Provider answer` with the order ID every five minutes. Ask PP for its decision on that order. Do not restore the booking by hand, because PP may still accept a cancellation it received earlier.

## Switch it on

The link is off by default. In `commerce-demo` the simulated owner then answers. In `commerce` quotes return 503. Enabling it turns the simulated prices, decisions and `/demo/bookings/{id}/outcome` off.

| Setting | Meaning |
| --- | --- |
| `COMMERCE_PROVIDER_KAFKA_ENABLED=true` | Use PP's topics for quotes, bookings, cancellations and settlements. |
| `COMMERCE_PROVIDER_KAFKA_QUOTE_REPLY_GROUP` | Consumer group for quote replies. Give each running instance its own, starting with `roomscanner.cp.commerce.` |
| `COMMERCE_PAYOUT_ACCOUNTS_ENABLED=true` | Also answer payout account requests. Off by default. |
| `COMMERCE_PAYOUT_RETURN_URL`, `COMMERCE_PAYOUT_REFRESH_URL` | The `https` pages in PP where Stripe sends a provider after setup, and after an expired link. |

Payout accounts use Stripe when `STRIPE_SECRET_KEY` holds a test-mode key. In `commerce-demo` without a key, a fixture answers instead: its link leads straight back to PP and the account is then `READY`.

Every Commerce instance must use the same setting, so change it with all of them stopped:

1. Settle open orders first. The side that did not accept an order cannot decide it. These list open orders, messages without an answer and unfinished payments. All three should be empty:

   ```sql
   SELECT id, status FROM commerce_booking
   WHERE status NOT IN ('REJECTED', 'CANCELLED_BY_CUSTOMER', 'CANCELLED_BY_PROVIDER')
     AND NOT (status = 'CONFIRMED' AND check_out < current_date);

   SELECT o.id, o.kind, o.payload->>'orderId' AS order_id FROM commerce_outbox o
   WHERE o.kind IN ('BOOKING_CREATE', 'BOOKING_CANCEL', 'PAYMENT_SETTLEMENT')
     AND NOT EXISTS (SELECT 1 FROM commerce_inbox i
       WHERE i.source = 'local' AND i.event_id = o.id::text);

   SELECT payment_id, operation, status FROM commerce_settlement WHERE status IN ('READY', 'PENDING');
   ```

2. Stop every instance. An instance from before migration V14 must not run after it, because its new orders would not get the ID it sends to PP.
3. Change the setting and start them again.

`infra/data/kafka.sh` creates the topics Commerce writes, its dead-letter topics and its permissions. [PP's login script](#give-pp-its-login) creates the topics PP writes. Commerce refuses to start if a topic is missing, if the reply group is blank, or if the broker connection is not `SASL_SSL` with hostname checks.

To roll back, follow the same steps with `false`. Work that finished on either transport stays finished.

## Give PP its login

**For a remote paired Testing session, do not run the onboarding steps below by default.**
The [shared Testing broker proposal](https://github.com/ISYS3462-Squad10HN/api-contract/pull/53#issuecomment-8262760103) needs two decisions before anyone shares connection details:

- CP and PP agree who hosts the broker, which client connects, and the test window. The Docker network below is for containers on one host. A remote client needs an approved Kafka-only private route to both the bootstrap and advertised broker addresses, with TLS hostname verification. The public website address is not a Kafka endpoint.
- Agree the exchanges and consumer groups. A catalogue-only session needs the `room-search` and `provider-rooms` requests and replies, not booking or settlement access. The login below also covers bookings, settlements, ratings, reviews and all `pp-` groups. Do not issue it for that narrower session; use a separately reviewed, scope-limited Testing identity.

Until those decisions are recorded and the scoped route and identity are ready, leave the current Testing setup unchanged. Exchange connection details privately; neither Production nor public media delivery is part of this Kafka handoff.

`infra/data/provider-portal.sh` creates one broker login, `provider-portal`, and the topics the two portals share for rooms, bookings, settlements, ratings and reviews, with the dead-letter topics PP writes. PP can read what CP sends, write its answers and use consumer groups whose names start with `pp-`. It cannot see CP's internal topics.

Event suggestions are not included. PP has no consumer for `rs.cp.pp.event-suggestion.request` yet, and a new group would start with the oldest requests, including ones the fixture answered. Once PP names that group, add both topics to the script together with a `settle` line for it. [Provider #19](https://github.com/ISYS3462-Squad10HN/provider/issues/19) tracks PP's side. Until then, nobody answers event suggestions while the fixture provider is stopped.

1. Run `kafka.sh` first. Then stop everything that sends or answers these requests: PP's Booking and Property services, the fixture provider on Testing, and new searches and bookings. Keep them stopped until step 2 has finished.
2. Put a new password of at least 16 letters, digits, `-` or `_` in `PROVIDER_PORTAL_KAFKA_PASSWORD` in your shell. Then run the script. It ends with `The Provider Portal login is ready.`

   ```text
   docker compose --env-file infra/.env.dev -f infra/compose.dev.yml run --rm --no-deps -e PROVIDER_PORTAL_KAFKA_PASSWORD --entrypoint bash kafka-init /bootstrap/provider-portal.sh
   ```

   On Testing, copy the script to the server and use the project, files and `.env` from its [setup guide](../scripts/deploy/testing/README.md) instead.

3. Give PP the password through a private channel and the public `ca.crt`. PP's services read the certificate from a password-protected store:

   ```text
   keytool -importcert -noprompt -alias cp -file ca.crt -keystore cp-kafka.p12 -storepass <store password>
   ```

4. PP sets these values in its Booking and Property services:

   | Setting | Value |
   | --- | --- |
   | `KAFKA_BOOTSTRAP_SERVERS` | `kafka:9092` |
   | `KAFKA_SECURITY_PROTOCOL` | `SASL_SSL` |
   | `KAFKA_SASL_MECHANISM` | `SCRAM-SHA-512` |
   | `KAFKA_SASL_JAAS_CONFIG` | `org.apache.kafka.common.security.scram.ScramLoginModule required username="provider-portal" password="<password>";` |
   | `KAFKA_SSL_TRUSTSTORE_LOCATION`, `KAFKA_SSL_TRUSTSTORE_PASSWORD` | The store from step 3 |
   | `BOOKING_KAFKA_ENABLED` | `true`, Booking only. Without it Booking never answers. |

The broker announces itself as `kafka:9092` on a private network, so PP's containers must resolve that name. Do not put them on CP's `data` network, which also holds the databases. Make a network for Kafka and PP only:

```text
docker network create --internal cp-pp-kafka
docker network connect --alias kafka cp-pp-kafka <Kafka container>
```

Connect it again after the Kafka container is recreated. Opening Kafka to another machine is a separate change.

PP starts with new messages, not with the ones from before it joined. The script gives access last. Before that, it saves a starting position at the newest message for every partition that `pp-booking` and `pp-property` read, and checks each one. If one is missing or requests still arrive, it stops and PP has no access.

It never moves a group that already exists without a decision. If such a group has requests waiting or lacks a position, the script lists them and stops. Check which requests they are, then run it again with one more `-e`:

| Setting | Meaning |
| --- | --- |
| `PROVIDER_PORTAL_BACKLOG=skip` | PP never sees the requests that wait. Use it for old fixture bookings. |
| `PROVIDER_PORTAL_BACKLOG=keep` | PP answers them. Positions that are missing start at the newest message. |

A group that is in use must be stopped first. Only a login with the complete expected permissions, the existing SCRAM credential and every position saved can run the script again while PP is connected, for example for a new password. If the initial onboarding was interrupted, any incomplete or unexpected permission or credential state is refused before offsets or access are changed. Reconcile that state through the reviewed removal and onboarding procedure before retrying; do not treat a partial setup as routine password maintenance.

To remove access, run the same command with `remove` at the end. It also stops a client that is connected. Access is gone only when it ends with `The Provider Portal login is removed.` If Kafka cannot be reached or refuses the admin login, the script fails and says that access may remain. Run the script again to change the password. An open connection survives a password change, so restart Kafka too if the old password leaked.

## Check it

`ProviderBookingFlowTest`, `ProviderQuoteExchangeTest`, `ProviderPayoutAccountsTest` and `ProviderKafkaConfigurationTest` run in the normal build with a mocked broker.

`ProviderKafkaBrokerTest` completes one booking on a real broker. It needs a broker from `infra/compose.dev.yml` that `kafka.sh` has provisioned. It adds a `provider-check` login with its own reply topics, so use a throwaway broker. Run it from a container on the broker's network:

```text
RUN_PROVIDER_KAFKA=true KAFKA_BOOTSTRAP=kafka:9092 KAFKA_CA=<path to ca.crt>
DATA_ADMIN_PASSWORD=<admin password> COMMERCE_PASSWORD=<commerce password>
mvn -pl services/commerce-service -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ProviderKafkaBrokerTest test
```

It loses the first quote and the first create on purpose, sends a broken outcome and a repeated one, and expects one confirmed booking, one settlement report and one dead letter. It also checks that Commerce's login cannot write PP's outcome topic.

`ProviderPayoutBrokerTest` runs the same way. It asks for a status, a link for an unsupported country and a real link over the broker, with the fixture in place of Stripe, and checks that Commerce's login cannot write PP's request topic.

PP itself has not taken part in any of these checks.

## Open with PP

- May Commerce repeat the original paid create after normal retry exhaustion and repeated UNKNOWN? Keep reconciliation pending until the teams agree stable IDs, durable terminal closure and idempotency retention. No automatic resend or refund is authorized by UNKNOWN.
- May Commerce repeat a cancellation after its third resend, when PP still reports the booking as active?
- The Kafka contract lets PP use any text up to 64 characters as a booking ID. Commerce keeps the real reference for cancellation, outcome and settlement. A UUID-shaped provider ID can be displayed today; an opaque text provider ID must not be replaced with an invented public UUID. Propose an optional, separately named `providerBookingReference` (1–64 characters) to API Contract #28 / Team 20, retaining the existing UUID field for old readers. Because older strict schemas can reject unknown fields, ship a compatible reader and agree the pinned schema before emitting that field. Then verify the real text reference round-trips through Trips and cancellation. No wire change or activation in this PR.
- Commerce stores the owner's authoritative discount ID (including null) with the accepted quote. An omitted optional browser discount ID is not a replacement for that value; an explicitly supplied ID must match it. A QUOTED Kafka response must include an explicit null or text discount ID; omission or another type is refused. The pinned DiscountPolicy is Premium-only, so a Standard quote containing an ID or a positive discount amount is refused. Before capture, even an equal price/amount and unchanged owner quote ID must have the same discount identity. A previously saved quote lacking its authoritative discount ID cannot be repaired by guessing: if its confirmation differs, request a fresh quote. [API Contract #28 / Team 20 proposal](https://github.com/ISYS3462-Squad10HN/api-contract/issues/28#issuecomment-8010902395) asks to confirm the browser field remains optional and owner-authoritative; no new fields are emitted or activated.
- PP knows an order by the ID sent with its first quote. A verified declined attempt may be retried on that same quote; the logical owner order and browser recovery handle stay the same, while the failed payment/booking attempt and successful payment/booking identities are kept separate. Trips excludes unpaid attempts. The existing contract cannot expose a distinct logical order ID without an agreed compatible API extension; do not overwrite a failed attempt or reuse its payment ID. If a new price is explicitly requested, the prior unpaid intent may be superseded only through the existing accepted-quote rules.
