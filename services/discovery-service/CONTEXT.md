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

Party-aware local room lookup follows [API #58](https://github.com/ISYS3462-Squad10HN/api-contract/pull/58).
The optional CP room fields are validated before choosing a catalogue. Discovery
sends the extended request only when the local route supplies a verified revision
covering all eligible Provider responders for that request shape. Branch-only
detail requires its own proof before forwarding and falls back to checking the
selected branch locally on legacy routes. A branchless quantity-only detail
requires the agreed exclusive quantity route. Discovery rechecks the same proof
when the reply arrives. The application currently has no production binding for that
proof. Keep the Web build setting `VITE_PP_ROOM_PARTY` off until the paired replay
and rollback checks pass.

The public gateway accepts GET /api/providers/search and passes the query to
Discovery without browser authorization or cookies. JP and KR use the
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
Full text, shared PMS markets and room lookups use separate opt-in ports. See the transport checks below.

For normal search without a city code, match the city name in its country before
requesting listings. JP and KR use the configured launch markets. Shared search
uses the PMS city directory for that request. An unknown or ambiguous market
returns a location error. A directory timeout returns search unavailable.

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


## Transport checks before activation

All switches default to off. An enabled transport needs authenticated TLS and its own
replica-specific `discovery.catalogue.reply-group`. Use one listener per instance. The listener
must own every partition of a reply topic and resolve its starting positions before a send.
A rebalance clears readiness. Do not reuse the same group on another instance. Verify startup,
reassignment and a lost reply on the deployed broker before treating this as replica evidence.

| Property | Requests and checks |
| --- | --- |
| `discovery.catalogue.enabled` | Existing local EXACT exchange. The independent room and ranked modes do not enable it. |
| `discovery.catalogue.rooms` | Write `rs.cp.pp.provider-rooms.request`, read `rs.pp.cp.provider-rooms.reply`. Require the original provider and an explicit cityCode echo. Dated rows use minimum stock over the stay. Undated rows project the count as listed stock with no eligible discount. |
| `discovery.catalogue.full-text` | Use the existing room-search pair with FULL_TEXT_V1. Preserve the raw query and provider order. Reject a missing or mismatched mode before interpreting errors. Keep browser sends off through [API #44](https://github.com/ISYS3462-Squad10HN/api-contract/pull/44) and the joint ranking and cursor replay. |
| `discovery.catalogue.pms` | Use the cities, providers and rooms pairs from [PMS Part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479c/technical-documents/pms-contract/01-search-operations.md). Grant request writes and response reads only. Check requester, owner, envelope, correlation, key, branch, money and pagination. Never forward dates or discounts. |

The room city echo is a **proposal** under [API #22](https://github.com/ISYS3462-Squad10HN/api-contract/issues/22).
The published AsyncAPI at 4beeeb8 does not require it. Do not switch on rooms until PP confirms
that shape, the undated count, real public UUIDs and the image policy. Missing or conflicting
market evidence must fail closed. A confirmed scoped NOT_FOUND maps to 404. Test wrong-market,
wrong-room and late replies through the public gateway. #35 party extensions remain separate.

For a reviewed shared-market build set `VITE_PMS_MARKETS` to the JSON array of public
`payload.items` from the authorized PMS city response. Include only the approved VN/TH
(SQUAD-9) and FR/DE (SQUAD-4) markets. Never put credentials in that variable. An empty array
removes shared choices. Without it the existing disconnected Hanoi shortcut remains available.
Refresh the build snapshot after registration changes. Discovery checks the current PMS registry
again on search and cold room links. An old browser option is not authority to read a listing.

Four of the 64 pending slots are reserved for the four exact workers. Room, ranked and PMS
requests share the other 60. Each send and reply must finish within the remaining budget,
even when the producer returns an already completed future. Exact retries and backoff share
an absolute 8.7-second limit. Room and ranked requests make one bounded attempt. PMS uses one 1.85-second budget shared by
the registry, provider and room reads for an interactive request. The PMS contract permits
stopping early. Overload and incomplete replies do not select a fixture or another owner.
Turn off browser sends first, drain in-flight calls, then disable the corresponding service flag.
A gated integration test does not prove the live ACLs, VM routing, rate limits or partner latency.

### Reply assignment recovery

If position or partition metadata times out during assignment, Discovery refuses sends.
The listener retries the full check on its consumer thread before a subsequent poll,
at most once a second, even without traffic. Revocation, loss and shutdown cancel the
retry. A split topic stays unavailable until a complete assignment is verified.
This does not replace the two-replica broker rehearsal under #113.

## Proposed shared-hotel rating projection (#267)

PMS-API-02 and PMS-API-03 can already return an authoritative combined rating
for a provider from another squad. Take it from the validated provider reply,
not the room reply. Do not add Customer's local reviews to it again, make a
separate rating request during discovery, or forward the local PP ratings feed.
Source freshness remains determined by PMS. Discovery preserves the original
`asOf` and never substitutes the lookup time or a guessed count.

This proposed **Customer-only, additive** response extension remains disabled
unless `discovery.pms.rating-projection-enabled=true` (Spring environment
variable `DISCOVERY_PMS_RATING_PROJECTION_ENABLED`). It does not itself turn on
the existing PMS catalogue transport. Confirm the versioned interface, exact PMS
Part 1/5 adoption, compatible readers and the paired #267/#98 acceptance before
enabling. No link, listing, price, inventory status or room branch changes.

| Existing GET response | Optional projection after approval |
| --- | --- |
| `/api/providers/search` | Each PMS provider item can carry `rating`; the existing optional `overallRating` and `reviewCount` scalars are populated only with complete source coverage and a known value. |
| `/api/providers/{providerId}/rooms` | The hotel object can carry `rating` from the cold PMS-API-03 provider lookup; the room array stays unchanged. |
| Individual room details or local JP/KR results | Unchanged. |

The `rating` object has explicit `overallAverage`, `reviewCount`, `asOf` and
`missingSources` members. Both expected sources missing means null average,
count and timestamp, and both squad codes in `missingSources`. A count of zero
has null average and a real source timestamp. It is verified absence of reviews
only when no source is missing. One missing source yields partial coverage,
even if the other source reports zero. An absent or malformed rating is omitted
without discarding validated inventory or selecting another source. Unexpected
or duplicate missing-source IDs and integers too large for the browser are not
projected. No raw upstream rating fields are copied.

Verify ordinary shared hotel links through the gateway without earlier search
state, show both the provider rating and the selected provider's own room
listings, and keep unfamiliar or disabled data distinct from confirmed zero.
Verify a foreign provider's PMS rating is never recombined locally. Test
partial and all-missing coverage, withdrawn providers, legacy PMS replies,
transport outage, and gate-off rollback. This does not deliver local hotel
ratings, public review pages, PMS-API-19/20 or paired broker acceptance.

Normal explicit local JP/KR room-list/detail requests reached via Event city-search links use the same pinned PP market directory as [Event](../event-service/CONTEXT.md). The existing general name-only launch-market resolver, shared owner paths, and Testing fixture policy remain unchanged; the owner still supplies scoped replies and all catalogue/availability and failure checks continue. Keep the pin synchronized across each independent build context. This is source compatibility only, not signed paired PP acceptance.
