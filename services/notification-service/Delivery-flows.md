# Customer notifications

[Service boundary](../../architecture/notification-boundary.md) · [M2 views](../../docs/design/M2-C4-Views.md) · [Delivery task](https://github.com/ISYS3462-Squad10HN/customer/issues/281)

This map separates the Customer Portal SRS v1.2 triggers from extra channels proposed for the portal. Push means an in-app update over server-sent events (SSE) while the Inbox is open. Closed-tab Web Push and operating system notifications are outside this contract.

| Producer and trigger | Email | Inbox and live push | When to hold delivery |
| --- | --- | --- | --- |
| Identity grants an activation challenge (CP-REG-S03, #18) | Activation link | No | Keep the existing Identity sender until an agreed cutover. Never send through both paths. |
| Identity accepts a password reset request (#19, proposed in #279) | Private recovery link through Identity | No | Keep reset tokens and account existence out of shared delivery. Notification has no reset sender. |
| Commerce receives authoritative booking confirmation (CP-MONEY-S01, #93) | Confirmation | BOOKING_CONFIRMED, additional channel | Capture, pending, timeouts and unknown results cannot confirm a stay. |
| Commerce receives successful cancellation (CP-MONEY-M02) | No | BOOKING_CANCELLED, including Standard customers | A request alone cannot announce success or a refund. |
| Commerce confirms money was returned | No | REFUND_COMPLETED, additional notice | Wait for the final payment result, even after cancellation. |
| Commerce confirms Premium expired (CP-SUB-S02, #94) | Only with an explicit expiry email preference | MEMBERSHIP_EXPIRED, additional notice | Commerce verifies expiry and renewal before emitting the intent. A missing or disabled email preference keeps the Inbox update and queues no email. |
| Regional Engagement releases eligible suggestions (CP-EVENT-M01–03/U01–03, #109, #111, #114) | No | EVENT_ROOMS_SUGGESTED with city Search and up to two ranked providers | The producer owns the immediate or two-month schedule. Recheck active Premium, favourite and event at acceptance, read and push. Retry unavailable checks. |

Login, SSO, favourites, checkout declines and payment retries use inline status. A notification cannot charge a card, change entitlement or settle a booking.

## Delivery and privacy

- Publish from the owning service's transactional outbox after its decision. The Java intent is internal. Review versioned Kafka contracts, permissions and producer replay keys before connecting any topic.
- Apply the SQL migration in Notification PostgreSQL before enabling delivery. A unique recipient and intent pair commits the Inbox item and mail attempt together. Identical retries reuse the notification ID. Conflicting payloads are rejected.
- Identity handles activation and password recovery privately. The transactional relay resolves verified contacts at delivery time. Never put a raw token, email address or payment response into the intent. Relay acceptance does not prove receipt. A lost acknowledgement can duplicate mail. Pass the same intent key on retry. A worker claims a 120-second lease and retries after 30 and 60 seconds before terminal failure. Monitor failed rows before manual replay.
- The gateway must verify routing and strip the API prefix. GET /api/notifications reads a recipient-scoped page. GET /api/notifications/stream carries only an ID and type. The client refreshes the authorised list on a hint or reconnect. Last-Event-ID is scoped to that customer. The service checks the customer again after reading the page or resolving the stream cursor. If the session expires or switches customers during that read, the request returns 401 before the stream opens. No customer ID is trusted from a query parameter.
- With a valid session, an unknown cursor and another customer's cursor both return an empty 410 with `Cache-Control: no-store`. Discard that cursor, reload the signed-in customer's Inbox and reconnect without it. Preserve the cursor on a temporary 503. Stop the stream on a final 401.
- The recovery tests use [`streamMyNotifications` at e619b25](https://github.com/ISYS3462-Squad10HN/api-contract/blob/e619b2549b1a9732d6fc9422a1bfa3186403303b/API%20contracts/customer-portal.openapi.yaml), merged in [API #47](https://github.com/ISYS3462-Squad10HN/api-contract/pull/47). This pin covers only the browser stream. The CP–PP message baseline stays unchanged.
- The gateway test uses a synthetic upstream. Before activation, verify the real gateway under [#281](https://github.com/ISYS3462-Squad10HN/customer/issues/281). On desktop and phone, disconnect after a hint, revoke the session and reconnect with the old cursor. Expect 401 and no further retries. Sign in as a second customer and verify the first request omits `Last-Event-ID` and the snapshot contains only that customer's items.
- Wire verified Sessions before enabling notification.inbox.enabled, and the private Relay before notification.mail.enabled. notification.delivery.enabled can start without current Eligibility. Event suggestions then stay unavailable, and other notices work. Disable the corresponding switches to roll back. Retain rows for replay and stop the previous sender before cutover.

## Commerce notices

Commerce sends its decided notices from its outbox to `roomscanner.cp.commerce.notice`, keyed by customer:

```json
{"version":1,"intentId":"<uuid>","recipient":"<customer uuid>","kind":"BOOKING_CONFIRMED","bookingId":"<booking uuid>"}
```

- `kind` is `BOOKING_CONFIRMED`, `BOOKING_CANCELLED`, `REFUND_COMPLETED` or `MEMBERSHIP_EXPIRED`. The first three need `bookingId`, and an expiry must not have one.
- The same notice always has the same `intentId`, so a repeat shows once.
- Commerce drops a confirmation once the booking is cancelled, and holds it while a cancellation is undecided. It drops an expiry when the customer already has a new membership.
- Commerce records the confirmation once, when it accepts the hotel's approval of a booking whose payment is captured. It does not wait for the hotel's release or bank payout. Both teams agreed this in API Contract #52 ([Team 19](https://github.com/ISYS3462-Squad10HN/api-contract/pull/52#issuecomment-8194938209), [Team 20](https://github.com/ISYS3462-Squad10HN/api-contract/pull/52#issuecomment-8195303664)).
- A booking approved while a cancellation is undecided is confirmed only if the hotel refuses the cancellation.
- A cancellation also stops a confirmation email that is still queued or waiting for a retry. The Inbox keeps both entries. An email already handed to the mail service cannot be called back.
- Notification sets a malformed, unknown or conflicting message aside in `roomscanner.cp.notification.notice.dlq`. It retries a database outage until it ends.
- Commerce has no stored preference for expiry email, so an expiry only appears in the Inbox.
- PMS bookings do not send notices yet.

**Turn it on** in this order: run `infra/data/kafka.sh`, apply V1 and V2, set `NOTIFICATION_DELIVERY_ENABLED=true` and `NOTIFICATION_NOTICES_ENABLED=true`, then `COMMERCE_NOTICES_ENABLED=true`. Commerce sends every notice still waiting in its outbox, so check the old ones first. Notification also queues a confirmation email for each confirmation. It sends them once `notification.mail.enabled` is on, so review that queue before turning mail on.

**Turn it off** by setting both notice switches to `false`. Unsent notices stay in Commerce's outbox. With the fixture profile, the local relay takes notices while the switch is off, so set `COMMERCE_RELAY_ENABLED=false` first to keep them.

The topic keeps a message for 7 days. If Notification is down for longer, older notices are lost.

Production does not pass these switches to the containers yet. Add them with the other Commerce settings before you turn the link on there.

`NoticeKafkaBrokerTest` checks the topic, permissions, Inbox and refused messages on a real broker. It runs only with `RUN_NOTICE_KAFKA=true`, `KAFKA_BOOTSTRAP`, `KAFKA_CA`, `COMMERCE_PASSWORD` and `NOTIFICATION_PASSWORD`.

## Concurrent delivery

Apply V1 and V2 in order while delivery is disabled. V2 adds a lock row for each recipient on their first write. All writers must use the updated store before enabling delivery. A write takes that recipient's row lock before allocating a sequence number and holds it through commit. An open stream and a reconnect can therefore advance past a committed row without skipping a slower write for the same customer. Keep lock rows for as long as writers can target the recipient. On rollback stop writers before reverting the application and leave both tables in place.

Each mail claim returns its own payload and attempt number in the same update. A worker checks that the lease is still current before calling the relay. A late result can only change its own pending, unexpired attempt. The relay still needs the stable intent key because a lease can expire during an external send.

## Database and HTTP verification

NotificationPostgresTest runs the migration in a unique schema on PostgreSQL 17. It starts the service on a random loopback port. The test submits concurrent copies of one confirmation, races two mail workers, reads the Inbox over HTTP, checks pagination and account isolation, and verifies cancellation hints on a new connection and on reconnect. The test supplies the session, eligibility and relay adapters. The enabled service checks for the expected table columns at startup.

The notification-service verification job supplies a disposable database. To run locally, set NOTIFICATION_TEST_JDBC_URL to jdbc:postgresql://127.0.0.1:PORT/notification_test with a numeric port and set NOTIFICATION_TEST_JDBC_USER and NOTIFICATION_TEST_JDBC_PASSWORD for a disposable role that can create schemas. Run `mvn -pl services/notification-service -am verify`. The PostgreSQL tests skip when the URL is absent. They refuse other database names and remote hosts.

## Seoul replay

The [Team 20 decision](https://github.com/ISYS3462-Squad10HN/api-contract/pull/41#issuecomment-7879725912) covers the nights of 10 and 11 January 2027, with checkout on 12 January in Seoul. A single-day event needs one night. Provider Portal excludes second-night sellouts. A ratings outage retries with the same correlation within budget. Only a successful empty lookup means no providers.

NotificationPostgresTest starts after ranking. It preserves both providers in partner order. Replaying 52.00 as 52 and 4.90 as 4.9 returns the existing item. A changed cent or reversed ranking conflicts. Losing eligibility hides the item from both history and live hints. These checks do not exercise the partner lookup.

## Event suggestion handoff under review

[Event](../event-service/CONTEXT.md) supplies a private version 1 message with the original correlation UUID as `intentId`, the recipient UUID, event details and up to two ranked providers. The receiver requires both delivery and `notification.suggestions.enabled=true` and an authenticated Event source. Follow the [private transport decision](../../verification/event-inbox/README.md#access-before-activation). Only a trusted Event adapter may invoke `SuggestionReceiver`. It has no HTTP endpoint or partner topic subscription. The recipient stays inside the Customer Portal.

Notification fixes the type to `EVENT_ROOMS_SUGGESTED` and uses the original correlation, recipient and event for authoritative Event checks at acceptance, history and SSE. The check must also succeed after a restart. A new favourite never revives an old correlation. An identical replay acknowledges the existing entry. A conflict fails. Unavailable eligibility must propagate to the sender for retry. A successful write permits Inbox and SSE only. The sender must authenticate as Event before any deployment can enable this path.

## Evidence still needed

Test a real gateway session and revocation, and confirm Kafka and the sandbox mailbox. In Seoul, favourite one event, replay the same reply, check one item and its city link, then remove the favourite. Repeat cancellation on a Standard account and reconnect after a missed update. Verify an unrelated account sees nothing. Record desktop and phone evidence. Direct service tests cannot prove partner, relay or deployment readiness.

## Transactional SMTP candidate for #281

The Notification worker can submit a booking confirmation or an explicitly opted-in expiry reminder. The outbox applies the preference before queuing. The relay also rejects activation, reset, cancellation, refund and event mail. Event suggestions remain in the recipient's Inbox and open SSE stream.

Delivery, mail and SMTP are separate opt-ins. Keep notification.mail.enabled and notification.mail.smtp.enabled off. No production VerifiedMailbox implementation is provided. When the SMTP path is selected, startup requires an approved private lookup and dedicated settings under notification.mail.smtp (host, port, from, username and password). Supply secrets only through the protected runtime. Do not reuse Identity's network exception, credentials or synthetic sink. The private lookup must bind the recipient UUID to the current verified mailbox, return empty for a missing verified address and signal outages for retry. No public lookup route or shared Identity database is required.

Before rollout, agree lookup ownership, access control and timeouts with Identity and confirm independent egress with the Testing operator. Verify SMTP authentication after STARTTLS, an approved test recipient, one confirmed booking, expiry preference on/off, cancellation before pickup and an unrelated recipient. Keep credentials, addresses, tokens and raw SMTP errors out of evidence. A stable Message-ID helps identify retries but cannot guarantee exactly-once delivery. To stop submission, disable both mail switches and restart while retaining pending rows and Inbox service.

The local TransactionalMailTest uses a disposable loopback certificate and test credentials. It does not prove external connectivity, Gmail acceptance or mailbox receipt.

Each submission gets up to 60 seconds for contact lookup, connection and SMTP acknowledgement combined. The worker also reserves 30 seconds of its two-minute claim for recording the outcome. The lookup receives the remaining attempt budget and must cap its I/O, honor cancellation and distinguish a temporary outage from an absent verified address. A lookup returning after the deadline cannot start submission. If the relay accepts a message but its acknowledgement is lost, a retry may still duplicate it.
