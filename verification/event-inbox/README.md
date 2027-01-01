# Seoul suggestion verification

[Customer #109](https://github.com/ISYS3462-Squad10HN/customer/issues/109) and [#281](https://github.com/ISYS3462-Squad10HN/customer/issues/281) cover CP-EVENT-M01–03/U01–03 and INT-U01–03. This fixture uses the real Event dispatcher and listener, two disposable PostgreSQL schemas and an embedded Kafka broker. The Provider and Premium decisions are fixtures. The private handoff runs in process.

## Run locally

Use Java 25 and Maven from the repository root. Use only a disposable PostgreSQL database called `notification_test` on IPv4 loopback. Set `NOTIFICATION_TEST_JDBC_URL` to `jdbc:postgresql://127.0.0.1:PORT/notification_test` with the actual port. Supply `NOTIFICATION_TEST_JDBC_USER` and `NOTIFICATION_TEST_JDBC_PASSWORD` through the local environment. The test role needs schema creation in that database. Never use a shared target.

```sh
mvn -pl services/event-service,services/notification-service -am install
mvn -f verification/event-inbox/pom.xml test
```

The standalone test compiles both service sources without adding a runtime service dependency. It creates random schemas, applies Event V001–V004 and Notification V1–V2 and drops the fixture schemas on exit. The broker starts with both topics provisioned and automatic topic creation disabled.

Expect four passing tests. One checks disabled defaults. Each exchange case uses a separate broker and fresh schemas.

### Delayed reply after a retry

Run `mvn -f verification/event-inbox/pom.xml "-Dtest=EventInboxTest#delayedReplyAfterRetry" test`. After Kafka acknowledges the original request, the fixture makes only that request due for retry in its disposable schema. It does not wait 60 seconds or change the production retry policy.

The second publication must arrive at a later offset with the same key, correlation and body. Before replying, check that nothing has reached Notification. Deliver the delayed original success twice. Expect one accepted exchange, one Seoul Inbox row, one push hint across cursor reads, no mail and no other recipient access. This covers the delayed-answer scenario discussed in [#411](https://github.com/ISYS3462-Squad10HN/customer/pull/411) using a simulated Provider. It does not run the draft stand-in or the live partner.

### Completed request

`replayAndRevoke` saves a Seoul favourite, consumes the actual request and publishes the same reply twice. Expect the reply group's next offset to reach 2, one durable Inbox row, no mail, and no access for an untrusted source or another account. The exact Event bytes pass to the Notification receiver. Replaying them after rebuilding the store deduplicates. A description edit preserves access. Removing and saving again creates a new correlation and denies the old bytes at acceptance, history and SSE.

The fixture then replays the old reply twice and sends two matching `NO_AVAILABLE_PROVIDERS` replies for the new favourite. At offset 6, only the new Seoul event should be visible. Its date and city code remain available for Search, with no provider cards. Reading from the last push cursor must not repeat the hint. Neither notification queues email.

### Unanswered request

Run `mvn -f verification/event-inbox/pom.xml "-Dtest=EventInboxTest#firstReplyAfterReplacement" test` to isolate this case. Wait for the original publication acknowledgement without sending a reply. Remove and save the favourite again. Both acknowledged requests must use the same persisted favourite ID and Kafka key, with different correlation IDs.

Send the original success twice. At committed offset 2, the listener has buffered the old reply. Check that Event created no delivery intent and made no handoff to Notification. Neither account should have an item or a push hint. Only then send two empty replies for the replacement. At offset 4 the recipient should have one Seoul item with its date and city code, no hotels and one hint across cursor reads. The other account still receives nothing. No mail is queued.

## Testing route check

On the authorised Testing guest, run `bash verification/event-inbox/testing-readiness.sh` from a checkout or pipe the script to `bash -s` over an approved SSH session. It only sends anonymous GET requests to the [Testing nginx listener](../../infra/compose.testing-ingress.yml). It discards bodies and does not follow redirects. No credentials, broker access or feature changes are needed.

Expect HTTP 200 for health and 401 for each protected operation per the [Customer API](https://github.com/ISYS3462-Squad10HN/api-contract/blob/ed4c995/API%20contracts/customer-portal.openapi.yaml). A redirect, timeout, 404 or unexpected success fails the check. The synthetic event UUID probes the detail route without accessing real event data. PUT and DELETE are excluded from this anonymous probe.

If health passes but a protected path returns 404, the active gateway profile likely has no route for that path. Check the route and profile first. Redeploying the same configuration will not add a missing route. A 401 alone cannot prove the service behind the gateway is running. Record the signed deployment receipt separately before attributing a result to a revision.

For [#105](https://github.com/ISYS3462-Squad10HN/customer/issues/105), use approved test accounts to verify the locked catalogue (200), denied details and favourites (403) after expiry, and active Premium access. For [#281](https://github.com/ISYS3462-Squad10HN/customer/issues/281), verify recipient isolation, expired sessions, stale cursors and reconnects on desktop and phone using the [delivery checklist](../../services/notification-service/Delivery-flows.md). Keep partner replay and mailbox receipts separate.

## Access before activation

[Topic ownership](../../docs/api/README.md) and the [Notification boundary](../../architecture/notification-boundary.md) govern this proposal. The [local bootstrap ACL](../../infra/data/kafka.sh) for `roomscanner.cp.event.` does not grant access to either partner topic. Leave deployment disabled until CP infrastructure and [Provider #19](https://github.com/ISYS3462-Squad10HN/provider/issues/19) verify identities, TLS, partitions, replication, retention and the following literal resource permissions.

| Resource | CP Event | Provider suggestion identity |
| --- | --- | --- |
| `rs.cp.pp.event-suggestion.request` | Write, Describe | Read, Describe |
| `rs.pp.cp.event-suggestion.reply` | Read, Describe | Write, Describe |
| `roomscanner.cp.event.suggestions` consumer group | Read, Describe | None |
| Provider's separately approved request group | None | Read, Describe |

CP's broker administrator creates both topics before startup. No service receives topic creation, administration or wildcard access. Verify the producer's idempotence requirements with the operator. Test permitted directions and denial of reversed writes and unrelated identities. Only the Provider reply identity may publish partner replies. Notification needs no partner topic permissions.

The proposed private binding must authenticate Event on each call using verified workload identity over mutual TLS. Never trust a caller-supplied role, topic name or header. Notification calls Event under its own verified identity with recipient, event and the original correlation. Map an unavailable Event or Commerce check to `EligibilityUnavailable`. Only Event authorizes the current plan. No network adapter or certificate is installed here. Keep the [Event flags](../../services/event-service/CONTEXT.md) and [Notification flags](../../services/notification-service/Delivery-flows.md) off until these checks and the contract review pass. Disable workers and restart to roll back without dropping pending records.

## Contract limits

[API #25](https://github.com/ISYS3462-Squad10HN/api-contract/issues/25#issuecomment-7801479945) and [merged #41](https://github.com/ISYS3462-Squad10HN/api-contract/commit/65f71cf8db7390f43c192e1b024e1037ef04a35e) require fresh provider averages at processing time. PP owns freshness, inventory and selection. Event rejects unrated, explicitly unavailable, duplicate or out-of-order results. Rating descends and equal scores use ascending provider ID. Never sort or synthesize missing stays. The reply cannot independently prove freshness.

Kafka PpId is opaque. The browser PpId accepts bare UUIDs. Pass only the same UUID value with its original version. Preserve incompatible source data as BLOCKED and seek partner agreement before activation. No prefix stripping, synthetic mapping or PMS authority change.

## Recovery

The proposed local limit is four claims per phase including the first, with a 60-second lease. A valid matching reply is stored before the listener returns. A lost producer acknowledgement requires another acknowledged publication with the same identity. Pending eligibility never blocks later offsets. If persistence fails, the container stops without acknowledging the failed record. Restore database access and restart the listener from the committed offset.

Inspect `SELECT correlation_id, phase FROM regional_event_exchange_failures` in Event only. Do not log payloads. REQUEST means publication or reply timed out. A late matching reply for an acknowledged request can still proceed. ELIGIBILITY retains the original reply. DELIVERY retains the same intent. INCOMPATIBLE needs a reviewed data or contract correction.

After verifying the current plan and fixing the cause, an authorized operator may grant one extra attempt in the affected phase. Use a transaction, lock the row by correlation ID and check the failure phase again. Increment only the matching `request_budget`, `reply_budget` or `delivery_budget` by one. Record the reason and outcome on the issue. Never reset attempts, fabricate an acknowledgement or change the correlation. Verify the failure clears or escalate. An outage cannot become an empty result.

Live PP replay, deployment, mailbox, [device recovery #111](https://github.com/ISYS3462-Squad10HN/customer/issues/111) and [timing #114](https://github.com/ISYS3462-Squad10HN/customer/issues/114) require separate evidence.
