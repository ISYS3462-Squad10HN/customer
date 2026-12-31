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

### A cancellation that never gets an answer

If PP leaves all four cancellation messages undecided and later still reports the booking as active, Commerce does not ask again. The order stays in "cancellation requested", and any payment release waits. Commerce logs `still has no Provider answer` with the order ID every five minutes. Ask PP for its decision on that order. Do not restore the booking by hand, because PP may still accept a cancellation it received earlier.

## Switch it on

The link is off by default. In `commerce-demo` the simulated owner then answers. In `commerce` quotes return 503. Enabling it turns the simulated prices, decisions and `/demo/bookings/{id}/outcome` off.

| Setting | Meaning |
| --- | --- |
| `COMMERCE_PROVIDER_KAFKA_ENABLED=true` | Use PP's topics for quotes, bookings, cancellations and settlements. |
| `COMMERCE_PROVIDER_KAFKA_QUOTE_REPLY_GROUP` | Consumer group for quote replies. Give each running instance its own, starting with `roomscanner.cp.commerce.` |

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

`ProviderBookingFlowTest`, `ProviderQuoteExchangeTest` and `ProviderKafkaConfigurationTest` run in the normal build with a mocked broker.

`ProviderKafkaBrokerTest` completes one booking on a real broker. It needs a broker from `infra/compose.dev.yml` that `kafka.sh` has provisioned. It adds a `provider-check` login with its own reply topics, so use a throwaway broker. Run it from a container on the broker's network:

```text
RUN_PROVIDER_KAFKA=true KAFKA_BOOTSTRAP=kafka:9092 KAFKA_CA=<path to ca.crt>
DATA_ADMIN_PASSWORD=<admin password> COMMERCE_PASSWORD=<commerce password>
mvn -pl services/commerce-service -Dtest=ProviderKafkaBrokerTest test
```

It loses the first quote and the first create on purpose, sends a broken outcome and a repeated one, and expects one confirmed booking, one settlement report and one dead letter. It also checks that Commerce's login cannot write PP's outcome topic.

PP itself has not taken part in any of these checks.

## Open with PP

- May Commerce repeat the original paid create after normal retry exhaustion and repeated UNKNOWN? Keep reconciliation pending until the teams agree stable IDs, durable terminal closure and idempotency retention. No automatic resend or refund is authorized by UNKNOWN.
- May Commerce repeat a cancellation after its third resend, when PP still reports the booking as active?
- The Kafka contract lets PP use any text up to 64 characters as a booking ID. Commerce keeps the real reference for cancellation, outcome and settlement. A UUID-shaped provider ID can be displayed today; an opaque text provider ID must not be replaced with an invented public UUID. Propose an optional, separately named `providerBookingReference` (1–64 characters) to API Contract #28 / Team 20, retaining the existing UUID field for old readers. Because older strict schemas can reject unknown fields, ship a compatible reader and agree the pinned schema before emitting that field. Then verify the real text reference round-trips through Trips and cancellation. No wire change or activation in this PR.
- Commerce stores the owner's authoritative discount ID (including null) with the accepted quote. An omitted optional browser discount ID is not a replacement for that value; an explicitly supplied ID must match it. A QUOTED Kafka response must include an explicit null or text discount ID; omission or another type is refused. The pinned DiscountPolicy is Premium-only, so a Standard quote containing an ID or a positive discount amount is refused. Before capture, even an equal price/amount and unchanged owner quote ID must have the same discount identity. A previously saved quote lacking its authoritative discount ID cannot be repaired by guessing: if its confirmation differs, request a fresh quote. [API Contract #28 / Team 20 proposal](https://github.com/ISYS3462-Squad10HN/api-contract/issues/28#issuecomment-8010902395) asks to confirm the browser field remains optional and owner-authoritative; no new fields are emitted or activated.
- PP knows an order by the ID sent with its first quote. A verified declined attempt may be retried on that same quote; the logical owner order and browser recovery handle stay the same, while the failed payment/booking attempt and successful payment/booking identities are kept separate. Trips excludes unpaid attempts. The existing contract cannot expose a distinct logical order ID without an agreed compatible API extension; do not overwrite a failed attempt or reuse its payment ID. If a new price is explicitly requested, the prior unpaid intent may be superseded only through the existing accepted-quote rules.
