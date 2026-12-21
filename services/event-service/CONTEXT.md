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

## Favourite planning (#114, CP-EVENT-U03)

After applying Event migrations V001 and V002, set `roomscanner.event.planning.enabled=true` to run the planner. It is off by default. Each pass handles up to 25 events, one transaction per event, with a default delay of 1000 ms between passes (`roomscanner.event.planning.delay-ms`). Stop the worker by disabling the setting and restarting. Pending work remains in PostgreSQL.

For the Seoul fixture starting 12 April 2027, a December favourite is due at midnight on 11 February in Seoul. A favourite processed inside the window is due immediately. Check `regional_event_suggestion_job` for one row per favourite and the current schedule version. An unrelated edit must preserve a sent correlation. Removal cancels the job.

Planning sets a due time only. Before sending, the dispatcher must recheck the active favourite, current event version and Premium entitlement. Kafka replay and Inbox delivery need separate evidence under #109 and #111.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Verify current favourite and schedule revisions and Premium expiry before delivery. Hand permitted delivery intents to Notification once the contract is reviewed.
