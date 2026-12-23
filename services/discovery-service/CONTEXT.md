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

The public gateway accepts GET /api/providers/search, /api/providers/{providerId}/rooms and
/api/providers/{providerId}/rooms/{roomId}. It passes the query to Discovery without browser
authorization or cookies. JP and KR use the
[exact search exchange](https://github.com/ISYS3462-Squad10HN/api-contract/blob/65f71cf8db7390f43c192e1b024e1037ef04a35e/API%20contracts/customer-provider.asyncapi.yaml).
The provider must confirm the contract and supply real data before activation.
Local listings follow the [agreed ID mapping](https://github.com/ISYS3462-Squad10HN/api-contract/blob/77f6065/API%20contracts/local-search-id-proposal.md)
(api-contract #13): every provider ID is an owner-issued, hyphenated UUID. The
Kafka schema still allows legacy keys because it serves other exchanges, so PP
must map a legacy key to a permanent public UUID before it serves the listing.
Discovery keeps a valid UUID exactly as received. It fails the whole page on any
other ID, and never strips a prefix, invents a replacement or passes a prefixed
key into a quote. Before activation, jointly replay one existing and one seeded
listing through search, room lookup and the first quote.
Full text, shared PMS markets and room lookups use separate ports.

Keep DISCOVERY_CATALOGUE_ENABLED unset until both Kafka topics exist and the
provider is ready, including the identity replay above. Configure authenticated Kafka over SASL_SSL with hostname
verification. Grant Discovery write and describe on rs.cp.pp.room-search.request,
read and describe on rs.pp.cp.room-search.reply and read access to its own
consumer group. Enabled startup refuses a blank group; there is no shared default.
Give each concurrently active instance a distinct
DISCOVERY_CATALOGUE_REPLY_GROUP under its approved group prefix. Never grant
Discovery permission to produce provider replies. For a reviewed activation,
configure DISCOVERY_CATALOGUE_ENABLED consistently on
Discovery and the public gateway. Only exact JP/KR search uses the longer HTTP
budget: up to four 2-second Kafka attempts with jitter (under 8.7 seconds
excluding scheduling), then 9 seconds at Discovery, 9.5 seconds at the gateway,
and the existing 10 seconds in the browser. PMS, full text and the default-off
path retain the 2/5/10-second budgets. After completion, late replies cannot complete a
new request. This is a code configuration, not evidence the partner is ready.

Require a known listing over HTTPS through the gateway, cursor continuity,
invalid-cursor handling and recovery after a missing reply. A readiness check
alone cannot prove catalogue availability. Disable the adapter if the partner
is unavailable. Search then returns 503 SEARCH_UNAVAILABLE, and #314 marks that
case NOT_CONNECTED. With the adapter enabled, a timeout or a rejected reply stays a
retryable 503 SEARCH_UNAVAILABLE. Neither falls back to demo data.
