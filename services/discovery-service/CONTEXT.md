# discovery-service

Provider search, room details, scoped result cursors and public result cache.

C4: [Discovery container](../../docs/design/M2-C4-Views.md#backend-container-diagram). Partners: Provider Portal, shared PMS.

## Inputs

- [Backend service contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep the Java packages under io.roomscanner.customer.discovery. Use domain for policies, application for use cases, and adapters/in or adapters/out for transport and storage as the first real feature needs them.
2. Add migrations only for this module's owned store. Use typed contracts or local projections for other services.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8082.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Keep the source squad through details and checkout. Test changed filters, stale pages, PP timeouts and duplicate provider IDs.

## Exact provider search

The public gateway accepts GET /api/providers/search and passes the query to
Discovery without browser authorization or cookies. JP and KR use the
[exact search exchange](https://github.com/ISYS3462-Squad10HN/api-contract/blob/65f71cf8db7390f43c192e1b024e1037ef04a35e/API%20contracts/customer-provider.asyncapi.yaml).
The provider must confirm the contract and supply real data before activation.
The pinned PP wire contract allows opaque provider IDs, including legacy
`prv-…` examples. The current Customer Portal path only accepts canonical
UUID-shaped provider IDs and fails the whole page on an incompatible ID; it does
not rewrite or silently skip any listing. Before enabling the adapter, get
provider confirmation that this deployment returns compatible IDs and jointly
replay existing and seeded listings through search, room lookup and the first
quote. If legacy IDs are returned, agree on a compatible identity contract first.
Full text, shared PMS markets and room lookups use separate ports.

Keep DISCOVERY_CATALOGUE_ENABLED unset until both Kafka topics exist and the
provider is ready, including the identity replay above. Configure authenticated Kafka over SASL_SSL with hostname
verification. Grant Discovery write and describe on rs.cp.pp.room-search.request,
read and describe on rs.pp.cp.room-search.reply and read access to its own
consumer group. Give each concurrently active instance a distinct
DISCOVERY_CATALOGUE_REPLY_GROUP under its approved group prefix. Never grant
Discovery permission to produce provider replies. Set DISCOVERY_CATALOGUE_ENABLED
to true in the approved deployment configuration and restart Discovery.

Require a known listing over HTTPS through the gateway, cursor continuity,
invalid-cursor handling and recovery after a missing reply. A readiness check
alone cannot prove catalogue availability. Disable the adapter if the partner
is unavailable. Search will then return 503 and will never fall back to demo data.
