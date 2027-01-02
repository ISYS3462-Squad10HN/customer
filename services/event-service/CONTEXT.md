# event-service

### Private gateway session (#105)

[Phong confirmed the Identity handoff](https://github.com/ISYS3462-Squad10HN/customer/issues/105#issuecomment-8253179206).
The adapter rejects cookies, authorization headers and the other service's
private credential even when the expected credential is present.

Keep `roomscanner.event.gateway-session.enabled` off. This opt-in filter on
`/events/*` supplies the servlet principal and CUSTOMER or ADMIN role. It does
not enable customer or admin endpoints. Before any rollout Vinh must confirm
the proposed header names and replace all incoming copies, remove the bearer
and restrict direct access. The current #454 bearer forwarding is incompatible.

The proposed private request has one `X-Event-Gateway` matching the Event-only
`GATEWAY_EVENT_SECRET`, `X-Customer-Role`, canonical UUIDs in `X-Customer-Id`,
`X-Session-Id` and `X-Token-Id`, and `X-Session-Expires-At` in Unix seconds.
No Identity signing key belongs here. The gateway checks revocation before
forwarding and Event checks expiry at entry. Missing or ambiguous identity
returns 401. Premium entitlement and admin authorization stay with their
existing controllers and services. Disable endpoints before removing the filter.

Local fixture acceptance: `mvn -pl services/event-service -am test`. The
controller/filter tests exercise customer ownership, Premium access, admin
read/write authorization and rejection of missing or browser-bearer credentials.
They prove only the provisional private-hop contract, not signed gateway access.

Regional events, favourites and suggestion policy. The [M2 Notification boundary](../../architecture/notification-boundary.md) moves inbox, SSE and channel delivery out of Regional Engagement without moving eligibility rules.

C4: [Regional Engagement container](../../docs/design/M2-C4-Views.md#backend-container-diagram), opened in the [Regional Engagement component view](../../docs/design/M2-C4-Views.md#backend-2-regional-engagement-service). Partner: Provider Portal. Notification owns channel delivery in the agreed M2 split; this bootstrap adds its scaffold only.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep the Java packages under io.roomscanner.customer.event. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8084.

## Customer reads and favourites (#25, #30, #105)

For [#25](https://github.com/ISYS3462-Squad10HN/customer/issues/25), RegisteredMarketDirectory uses the 1,978 registered JP/KR city codes and canonical names in local-event-city-directory.tsv. The source is [Provider markets at 1256aff9](https://github.com/ISYS3462-Squad10HN/provider/blob/1256aff92cce2741d87f5a1fa6f04f7df70497b5/services/provider-property/src/main/resources/markets.tsv). Provider resolves these cities for dated stays. A registered city without eligible stock returns a valid empty result. The PP source is Git blob `20934ebae733ab03b7a1c9a9c50fa0f47e9f9fea` (SHA-256 `c0cb291b4c74838621a63ef39b5889de83dcbf7ca2117427deda61833617b577`). The Event two-column projection preserves every row in source order (SHA-256 `735fe1080b7416717a2c43bea1b0e4c3426a674eb107bad191c9a51c0a5f9fcf`); PP has only Asia/Tokyo and Asia/Seoul respectively. Web and Discovery use exact independent copies of the PP source in their own build contexts, not the CP fixture. Tests pin these digests and validate scope. Refresh all three together on a reviewed PP revision. Normal exact event city-search links and explicit local room routes use this same pin; the general Discovery selector, shared discovery/booking and fixture availability remain unchanged. For shared catalogue reads, provision the same reviewed public PMS-API-01 payload.items array as [Discovery](../discovery-service/CONTEXT.md) in both the Web build (VITE_PMS_MARKETS) and Event startup (roomscanner.event.pms-markets). Use only current VN/TH or FR/DE registrations from the approved owners. Rebuild Web and restart Event together on registration changes. With no shared snapshot, the registered local JP/KR directory is available. No live registry listener is introduced. Never copy the Testing catalogue, shortcut links or credentials into this array.

Invalid snapshots fail startup. The Testing overlay (local,testing-fixtures) uses this same directory. Its synthetic suggestion records remain isolated in the Testing database and never supply registrations. Unknown, withdrawn, ambiguous or conflicting write selectors and mismatched zones fail validation. A removed market must be replaced before editing. Deletion remains available. Event dates are calendar days in the registered city zone. Registered Japanese and Korean cities are writable, including Osaka (JP-OSA) and Busan (KR-PUS). The editor and Event admin configuration exclude shared markets even when Discovery has registered them. The local PP dispatch query skips unsupported jobs before claiming an attempt. Under [Nam’s revised M2 scope](https://github.com/ISYS3462-Squad10HN/customer/pull/585#pullrequestreview-6591415962) and [PMS #36 freeze decision](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/issues/36#issuecomment-8310254542), keep the four shared Event recommendation countries deferred and submissions closed until the [dated owner exchange](https://github.com/ISYS3462-Squad10HN/api-contract/issues/25#issuecomment-8306260478) is agreed and tested under #109, #111 and #114. Do not route them to local PP or infer availability from PMS catalogue counts.

The admin list and detail use the customer read endpoints with a verified ADMIN session. Writes require the separate roomscanner.event.admin-http.enabled switch, disabled by default. After private gateway handoff and database readiness are confirmed, verify POST, list, detail, merge PATCH, DELETE and subsequent 404 with a disposable event. Check that customers receive 403 on writes. Disable the admin switch and restart to stop writes. Local H2 tests do not establish signed Testing acceptance.

The five customer operations in [OpenAPI 77f6065](https://github.com/ISYS3462-Squad10HN/api-contract/blob/77f6065/API%20contracts/customer-portal.openapi.yaml) default to off. Enable `roomscanner.event.customer-http.enabled` only behind a verified principal with a UUID subject and trusted admin role. Supply the current Commerce entitlement reader and V001–V003 database. Client headers cannot grant access. Disable the flag and restart to roll back.

Run `CustomerEventControllerTest` for CP-EVENT-S01 and M01. Standard and expired customers receive only locked IDs in the list and 403 on details. An entitlement outage returns 503 on protected customer reads and saves. A favourite PUT for a retained event without the exact local suggestion route also returns the existing 503 UNAVAILABLE before mutating the favourite under the event lock. Do not promise SCHEDULED or REQUESTED, even for an old active favourite. Existing favourites remain readable and removable; unsupported pending plans are cancelled rather than materializing an undeliverable job. Retain existing dispatch guards and refuse stale unsupported recipient eligibility. No new notification status or partner contract; an approved shared route and explicit recovery plan are still required. Removal remains available. The literal `/events/favorites` route lists only the current customer’s active favourites. A queued save returns `SCHEDULED` with the future cutoff or a null `notifyAt` when already due. Only the current sent job with a stored publication time returns `REQUESTED`. A dispatcher must reserve a unique correlation before sending and call `confirmPublication` only after a broker acknowledgement. V003 leaves historical timestamps unknown. Do not infer publication from a due time. Verify actual dispatch, replay and Inbox delivery separately under #109, #114 and #111.

## Premium from Commerce (#90, #105)

`roomscanner.event.entitlements.enabled=true` supplies the current Commerce entitlement reader. For each protected request, Event asks Commerce over Kafka and waits up to 3 seconds in total. It keeps no copy, because a copy cannot prove that it is current.

| Topic | Writer | Message |
| --- | --- | --- |
| `roomscanner.cp.event.entitlement.request` | Event | `{"version":1,"customerId":"<uuid>"}` |
| `roomscanner.cp.commerce.entitlement.reply` | Commerce | `{"version":1,"customerId":"<uuid>","startsAt":"<instant>","validUntil":"<instant>"}` |

- Both messages carry the same `kafka_correlationId` header. The key is random, not the customer ID.
- An answer without dates means the customer never had Premium. An expired period keeps its dates.
- No answer, or an answer that is invalid or for another customer, is an entitlement outage. Event then returns 503 and never grants or denies Premium on a guess.
- Both services start without the broker. If Kafka refuses a login or a permission, the listener stops until a restart.

Turn it on in this order: run `infra/data/kafka.sh`, set `COMMERCE_ENTITLEMENTS_ENABLED=true` on Commerce, then `ROOMSCANNER_EVENT_ENTITLEMENTS_ENABLED=true` on Event. Turn it off in the opposite order. With the switch off, Event still starts and serves everything that needs no Premium. Requests that need it get 503, never a guess. Production does not pass these settings to the containers yet.

`EntitlementKafkaBrokerTest` in both services checks the exchange and permissions on a real broker. It runs only with `RUN_ENTITLEMENT_KAFKA=true`, `KAFKA_BOOTSTRAP`, `KAFKA_CA`, `COMMERCE_PASSWORD` and `EVENT_PASSWORD`.

## Favourite planning (#114, CP-EVENT-U03)

After applying Event migrations V001 through V003, set `roomscanner.event.planning.enabled=true` to run the planner. It is off by default. Each pass handles up to 25 events, one transaction per event, with a default delay of 1000 ms between passes (`roomscanner.event.planning.delay-ms`). Stop the worker by disabling the setting and restarting. Pending work remains in PostgreSQL.

For the Seoul fixture starting 12 April 2027, a December favourite is due at midnight on 11 February in Seoul. A favourite processed inside the window is due immediately. Check `regional_event_suggestion_job` for one row per favourite and the current schedule version. An unrelated edit must preserve a sent correlation. Removal cancels the job.

## Kafka exchange (#109)

Apply Event migrations V001 through V004 in order. Provide the planner, an EventFavouriteService backed by current Commerce entitlements, and Kafka access to the request and reply topics. The customer HTTP configuration supplies this service when its own prerequisites are met. Keep the exchange disabled until those dependencies are available.

Set `roomscanner.event.exchange.enabled=true` to start the dispatcher and listener. Each pass claims one due job. The delay between passes defaults to 1 second (`roomscanner.event.exchange.delay-ms`). A missing acknowledgement or reply makes the same request eligible again after 60 seconds, up to four attempts including the first. This is a local retry setting. Only a broker acknowledgement marks the job sent. Disable the flag and restart to stop both workers without clearing pending requests.

For a Seoul Premium favourite, verify the favourite key, correlation and original dates on `rs.cp.pp.event-suggestion.request`. Replay a matching success twice and check that only one `regional_event_exchange` row holds a delivery body for that correlation. A removed favourite or stale schedule must produce no delivery. An invalid location completes without a delivery body. A Premium outage leaves work retryable. Only the CP broker administrator provisions the two topics. Follow the [access decision and local verification](../../verification/event-inbox/README.md) before enabling either worker.

### Private Inbox handoff (#109, #281)

The exchange records a pending delivery with the matching reply. The optional worker requires both the exchange flag and `roomscanner.event.exchange.inbox-enabled=true`, plus an explicitly supplied trusted `SuggestionInbox` adapter. No production binding is bundled. Keep the worker disabled pending review of the [Notification receiver](../notification-service/Delivery-flows.md) and transport.

The worker leases a row for 60 seconds and rechecks eligibility before forwarding it. Unknown outcomes retry with the original correlation ID within the [phase budget](../../verification/event-inbox/README.md#recovery). Only the current attempt can finish a lease. An acknowledgement records `ACCEPTED`, definitive ineligibility records `SUPPRESSED`, and a provider that cannot be represented in the browser contract records `BLOCKED`. Inspect blocked rows by correlation ID without logging payloads. Never replace opaque partner IDs with invented UUIDs.

Verify live Provider Portal traffic separately under #109 and Notification delivery under #111.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Verify current favourite and schedule revisions and Premium expiry before delivery. Hand permitted delivery intents to Notification once the contract is reviewed.
