# event-service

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

The five customer operations in [OpenAPI 77f6065](https://github.com/ISYS3462-Squad10HN/api-contract/blob/77f6065/API%20contracts/customer-portal.openapi.yaml) default to off. Enable `roomscanner.event.customer-http.enabled` only behind a verified principal with a UUID subject and trusted admin role. Supply the market directory, current Commerce entitlement reader and V001–V003 database. Client headers cannot grant access. Disable the flag and restart to roll back.

Run `CustomerEventControllerTest` for CP-EVENT-S01 and M01. Standard and expired customers receive only locked IDs in the list and 403 on details. An entitlement outage returns 503 on protected customer reads and saves. Removal remains available. The literal `/events/favorites` route lists only the current customer’s active favourites. A queued save returns `SCHEDULED` with the future cutoff or a null `notifyAt` when already due. Only the current sent job with a stored publication time returns `REQUESTED`. A dispatcher must reserve a unique correlation before sending and call `confirmPublication` only after a broker acknowledgement. V003 leaves historical timestamps unknown. Do not infer publication from a due time. Verify actual dispatch, replay and Inbox delivery separately under #109, #114 and #111.

## Favourite planning (#114, CP-EVENT-U03)

After applying Event migrations V001 through V003, set `roomscanner.event.planning.enabled=true` to run the planner. It is off by default. Each pass handles up to 25 events, one transaction per event, with a default delay of 1000 ms between passes (`roomscanner.event.planning.delay-ms`). Stop the worker by disabling the setting and restarting. Pending work remains in PostgreSQL.

For the Seoul fixture starting 12 April 2027, a December favourite is due at midnight on 11 February in Seoul. A favourite processed inside the window is due immediately. Check `regional_event_suggestion_job` for one row per favourite and the current schedule version. An unrelated edit must preserve a sent correlation. Removal cancels the job.

Planning sets a due time only. Before sending, the dispatcher must recheck the active favourite, current event version and Premium entitlement. Kafka replay and Inbox delivery need separate evidence under #109 and #111.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Verify current favourite and schedule revisions and Premium expiry before delivery. Hand permitted delivery intents to Notification once the contract is reviewed.
