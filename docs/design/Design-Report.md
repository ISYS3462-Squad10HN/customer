# RoomScanner Customer Portal • Milestone 1 design report

**Team 19 · Squad 10**

**Milestone deadline:** 4 December 2026, 18:00 Vietnam time

## 1. Scope and acceptance

RoomScanner lets customers find, book and review accommodation shared by Provider Portal (PP). Customer Portal (CP) owns customer accounts, Premium membership, event favourites and notifications, customer payment records, and provider reviews and rating calculations. PP is authoritative for catalogue, availability, reservations, receptionist decisions, stay eligibility and room discount policies. Squad 10 serves Japan and South Korea. The location catalogue covers both countries, including rural and island municipalities. The demo uses Tokyo and Seoul. An account's country of residence is an independent profile field.

The design targets Ultimo for backend, frontend and integration. The selected sandbox flow is escrow: CP captures the customer's payment and holds it on its Stripe platform until PP authorises release, which targets the escrow bonus (CP-MONEY-U04). Two-month favourite notification timing and full-text search are also bonus scope. The [requirements coverage](Requirements-Coverage.md), [six C4 views](C4-Views.md), [Customer Portal data model](Customer-Data-Model.md) and [squad integration model](Squad-Data-Model.md) describe the design and its acceptance scenarios.

## 2. Architecture decision

Keep the existing customer team monorepo decision. A single repository keeps changes to browser code, contracts, diagrams and deployment definitions reviewable together while the services remain independently deployable.

The CP design uses the five bounded contexts in [ADR-002](../decisions/ADR-002-customer-service-boundaries.md). Commerce owns booking coordination and payment state, Discovery owns search orchestration, and external adapters live with the use cases that own them. Keeping checkout, the payment ledger and the outbox in one Commerce database avoids a separate CP payment-service transaction during local order creation. PP and the payment provider still require reconciliation. The larger Commerce boundary means that booking and Premium can be affected by the same service failure.

| CP boundary | Owns | Interactions |
|---|---|---|
| Identity and Profile | Accounts, identifier routes, sessions, profile and avatar | REST through Gateway, Google OIDC, email and Redis. Kafka only for inter-service exchanges. |
| Discovery | Search request mapping, pagination, a 60-second search cache and the listing-source map for cross-squad bookings | REST from Gateway, Kafka to PP for its catalogue and to the shared PMS for authorised cross-squad discovery. PP stays authoritative for availability, policies, rooms and prices. |
| Commerce | CP order and payment ledger, payment outcomes and Premium validity | Stripe sandbox HTTPS, PP booking Kafka request/reply and outcomes, internal Kafka membership and booking events. PP decides approval or cancellation and authorises every release and refund; Commerce executes them in Stripe. |
| Regional Engagement | Event definitions, favourites, suggestions, customer inbox | Consumes Commerce entitlement events and receives PP suggestions over the agreed partner path. Delivers authorised real-time updates and uses email where designed. |
| Reviews | Provider-level reviews, archive and aggregated statistics | Kafka receives PP eligibility and statistic requests. Queries relevant shards. PMS-facing data requires a separately agreed scope. |
| Infrastructure | Browser ingress, service discovery and message delivery | Gateway routes REST to discovered services. Credential-protected Eureka registers instances. Kafka carries business traffic between services and the partner. |

Candidate stack uses Java 21 and Spring Boot with layered services, Spring Cloud Gateway, Eureka, React/TypeScript/Vite, PostgreSQL per service, Redis for routing/revocation/cache and Kafka. Controllers validate and translate DTOs. Use cases own domain policies and depend on ports. Adapters handle repositories, messaging and third-party APIs. Internal and external representations are separate. The browser reaches the gateway through the Machine 3 ingress on a single origin, so CORS stays closed. The gateway enforces access controls and request rate limits, and defines controlled errors for unavailable destinations. The current OpenAPI specifies 120 requests per minute per signed-in customer ID, 60 per minute per anonymous source IP, and 10 per minute per source IP on /auth endpoints. Over-limit requests receive HTTP 429 with Retry-After. Per-IP limits use the first `X-Forwarded-For` entry. The ingress overwrites that header with the connecting address, so a client cannot spoof its own limit key. The separate five-failures-in-60-seconds account lock rule applies across local email and phone access.

## 3. Deployment and failure boundaries

| Machine | Proposed placement |
|---|---|
| 1 | CP backend group A, including one Identity and one Reviews instance and their assigned stores |
| 2 | CP backend group B, including second Identity and Reviews instances and other CP services/stores |
| 3 | CP HTTPS ingress (TLS, security headers) and two static web containers |
| 4 | Squad Kafka, each portal's API gateway and authenticated service discovery, shared with PP |
| 5 | Shared PMS and its supporting storage |

Validate the five-machine deployment with Docker Compose first in M2, then target Kubernetes for the DEP-U06 bonus. PP agreed to the shared infrastructure and booking-instance redundancy. A second application instance protects against instance failure only while the required stores and broker are reachable. Single-copy shards, the routing directory and Machine 4 can still cause partial or full unavailability. Show controlled errors in those cases. Verify any additional store failover separately.

The lecturer clarified that each portal is assessed separately and may choose its own stack and effort level. Use the real PP interface for capabilities PP supplies. For higher-tier gaps, demonstrate CP through a standalone contract-compatible mock. The shared integration matrix must identify the real, adapted and mocked exchange paths, the side responsible for each, and the demo evidence available.

The [CP–PP integration decisions](CP-PP-Integration-Decisions.md) record the agreed pricing, release and refund responsibilities. The [API reference PR](https://github.com/ISYS3462-Group10HN/customer/pull/37) maps the published payloads and identifies the schema changes needed to carry those decisions.

The shared PMS is external to both portals. CP retrieves listings from the partner squad through PMS, while PP publishes eligible rooms. The squads agree how to adapt their systems and APIs, route cross-squad booking and availability requests, and authorise operations and fields. Milestone 1 evidence is a separate PMS contract, with a copy held by each squad. The [lecturer's PMS answers](https://github.com/8Knights-Squad-System-Architecture/pms-master/pull/1) record a mock option when the other squad is late.

## 4. Representative design traces

1. **Local login and recovery.** UI invokes an auth hook and service, then the Gateway selects an Identity instance through discovery. Identity resolves the route through Redis or the indexed directory, reads one shard, checks credentials and account lock, and issues the JWE and refresh token. Invalid credentials and temporary unavailability have different responses. An open breaker fails fast and probes for recovery. For SSO, the proposed flow verifies provider identity server-side. The provider callback returns the browser to a fixed SPA route with a short-lived, one-time hand-off code. The auth service exchanges that code for the CP session. Review the browser contract change in [#20](https://github.com/ISYS3462-Group10HN/customer/issues/20).
2. **Search and booking.** Discovery sends the selected country and market code with keywords and filters to PP and renders paginated public results. PP invalidates affected cached results on room and catalogue updates and caps their lifetime at 120 seconds. Commerce validates quantity against travellers, gets the authoritative price and Premium discount, captures the charge on CP's Stripe platform, and only then sends an idempotent booking request. PP reserves inventory pending approval without an automatic expiry. On approval PP authorises the release, and Commerce transfers the agreed amount to the hotel without a second charge. Quote expiry applies before accepted creation. An unknown outcome triggers reconciliation by order ID. For a refund, PP only decides. Commerce refunds the original charge, reverses any eligible hotel transfer in Stripe, and follows up on any failed recovery itself. It reports each result to PP separately, so a completed customer refund and an open recovery case are both visible. The customer sees the reservation status and the refund outcome separately. See the [integration decisions](CP-PP-Integration-Decisions.md#quotes-reservations-and-payment).
3. **Review.** Review eligibility comes from PP and opens on the first day of the stay. The proposed eligibility projection records the latest reservation revision and revokes eligibility on cancellation. CP checks ownership, eligibility and date, then stores provider-level Overall and subcategory scores in the provider's shard. Edits appear in subsequent on-demand aggregates. Deletion archives the review and excludes it from active reads. Repeated Kafka requests keep their correlation and query relevant shards only.
4. **Event suggestion.** An administrator manages events. Active Premium customers favourite an individual event. CP provisions both Kafka channels and sends the event and city context when suggestions are due. PP ranks up to two available providers. CP checks the current favourite, schedule version and entitlement before it sends the notification and city search link. The bonus scheduler uses the published OpenAPI cutoff in the event's local time zone and keeps the schedule on descriptive edits. Verify the published timing fixture end to end.
5. **Cross-squad discovery.** In the proposed M1 flow, Discovery maps a validated market to one source: local PP for Japan and South Korea, or PMS for Vietnam and Thailand. The room link carries the city code and original provider and room IDs so it can resolve its owner without a cached search. The owner verifies availability and quotes the requested stay before CP charges. A completed empty search displays **No rooms found**. An unavailable source returns a generic retry for the same search. Access, quote and booking semantics remain subject to the separate two-squad agreement in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31). See the [M1 search proposal](https://github.com/ISYS3462-Squad10HN/api-contract/pull/8) and [responsive wireframes](UX-Wireframes.md#cross-squad-city-search).

### Traceability for report review

Use the [requirements matrix](Requirements-Coverage.md) for the full ID ranges. The rows below identify what to open and what behavior to validate. These are proposed design cases, not claims that M2 or the partner services have run.

| Journey and requirement family | Design, model and owner | Success and failure to verify |
|---|---|---|
| [#18](https://github.com/ISYS3462-Squad10HN/customer/issues/18) [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19) [#20](https://github.com/ISYS3462-Squad10HN/customer/issues/20) [#21](https://github.com/ISYS3462-Squad10HN/customer/issues/21) · CP-REG, CP-LOGIN, CP-PROFILE | [Backend containers](C4-Views.md#backend-container-diagram) · [Identity and Profile](Customer-Data-Model.md#identity-and-profile); CP owns accounts, shard routing and sessions. | Activated account resolves to one shard and receives a JWE. Reject a replayed or expired hand-off; failed migration must not leave two authoritative routes. |
| [#22](https://github.com/ISYS3462-Squad10HN/customer/issues/22) · CP-SEARCH, PP-SEARCH | [Room Discovery](C4-Views.md#frontend-1-room-discovery-business-component) and [headless paging](C4-Views.md#frontend-2-headless-paged-results) · [Discovery model](Customer-Data-Model.md#discovery); PP owns its catalogue. | Qualifying results open the matching room; a confirmed empty search differs from an unavailable source. An expired reply must not replace the current result. |
| [#24](https://github.com/ISYS3462-Squad10HN/customer/issues/24) [#25](https://github.com/ISYS3462-Squad10HN/customer/issues/25) [#30](https://github.com/ISYS3462-Squad10HN/customer/issues/30) · CP-SUB, CP-EVENT, PP-EVENT | [Commerce](Customer-Data-Model.md#commerce) owns Premium and [Regional Engagement](Customer-Data-Model.md#regional-engagement) owns favourites and notification state; PP supplies ranked suggestions. | A verified payment grants entitlement and an eligible favourite can deliver a suggestion. Expiry, unfavourite or a stale schedule prevents delivery; replay must not send the same notification twice. |
| [#26](https://github.com/ISYS3462-Squad10HN/customer/issues/26) [#29](https://github.com/ISYS3462-Squad10HN/customer/issues/29) · CP-RATING, PP-SEARCH-U01 | [Reviews](Customer-Data-Model.md#reviews); PP supplies stay eligibility and provider IDs; CP owns reviews, archives and shard reads. | An eligible review participates in the aggregate until archived. A successful unrated lookup can return zero count; an unavailable shard must not look like zero. Preserve request/reply correlation. |
| [#27](https://github.com/ISYS3462-Squad10HN/customer/issues/27) [#28](https://github.com/ISYS3462-Squad10HN/customer/issues/28) · CP-BOOK, CP-MONEY and partner booking | [Commerce components](C4-Views.md#backend-1-commerce-service) · [Commerce model](Customer-Data-Model.md#commerce) · [payment flow](Payment-and-Refund-Flows.md); PP owns the reservation decision, CP owns money movement. | Capture once, then request reservation. A declined charge sends no booking command. A missing or out-of-order partner reply does not justify a duplicate charge or premature refund. |

**Scope authority for the review.** Use [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1), [CP SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1) and [PP SRS v1.3](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) as listed in [#10](https://github.com/ISYS3462-Squad10HN/customer/issues/10). For CP login, the coverage matrix records JWE as the Ultimo replacement for the Simplex JWS token, not a second login credential. Escrow, two-month favourite timing and full-text search are separately identified as bonuses in the [scope matrix](Requirements-Coverage.md#bonus-scope-from-the-lecturers-announcement). Do not treat bonus scope or a contract-compatible mock as an exemption from the corresponding baseline requirement. Trace the separate PMS contract under [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

## 5. Quality rationale and trade-offs

| Quality | Two advantages | Two limitations and mitigation |
|---|---|---|
| Maintainability | **1.** Commerce keeps each order, payment attempt and outbox write within one local boundary.<br>**2.** Room Discovery's UI, hooks and services let the mobile layout change without rewriting API transport. | **1.** Commerce contains booking and Premium policies, so keep their domain rules separate within the service.<br>**2.** Five deployable services increase the maintenance burden. Version the shared contracts and document data ownership. |
| Extensibility | **1.** Commerce can adapt a payment or PP integration behind a port while retaining existing use cases.<br>**2.** Search cards and the Trips table reuse paging behaviour with their own presentation. | **1.** Kafka schema changes still require compatibility checks with Provider Portal.<br>**2.** A headless hook can accumulate options that fit no screen well. Use two concrete consumers to check the shared interface. |
| Resilience | **1.** The Identity breaker bounds waits for an unavailable login instance and probes for recovery.<br>**2.** The Commerce outbox and durable deduplication protect order state when a Kafka message is replayed. | **1.** Shared infrastructure can interrupt multiple paths. Machine 4 loss affects both teams, and the single session Redis can force signed-in requests to return controlled 503 responses.<br>**2.** A second service instance cannot recover a failed single-copy shard. Verify store recovery separately. |
| Scalability | **1.** Provider-based review sharding directs a statistics request to the relevant shards and indexes the provider's review list.<br>**2.** Discovery and Reviews can scale independently of payment processing. | **1.** Popular providers or country-based account placement can skew load. Measure before adding replicas or re-sharding.<br>**2.** The shared broker and gateway on Machine 4 can cap throughput. Measure capacity before scaling the gateway. |
| Security | **1.** Short-lived JWE sessions and revocation reduce the usable life of a leaked credential.<br>**2.** Scoped partner data and per-service access contain disclosure. Kafka TLS, client authentication and topic ACLs enforce the broker boundary. | **1.** Browser TLS terminates at ingress. Private HTTP between hosts relies on network controls and host firewalls.<br>**2.** A stale route or entitlement projection can lead to an outdated access decision. Recheck the authoritative version and deny access when validity cannot be established. |
| Performance | **1.** Coalescing identical search requests avoids redundant PP calls. With upstream freshness and invalidation, Redis also serves repeated pages.<br>**2.** Fingerprinting lets repeat visits reuse cached frontend assets and revalidate only the HTML shell. | **1.** Kafka and sandbox capture add checkout latency. Measure each hop and bound retry time.<br>**2.** Cache misses and multi-shard queries are slower than cached or single-shard reads. Track latency and query scope. |

### Read-heavy path

Browsing, searching and reading reviews far outnumber bookings. Each read path is designed to be answered without reaching the authoritative owner when possible:

| Read | First answer | Freshness rule |
|---|---|---|
| Search and lazy-loaded pages | Discovery combines identical in-flight requests. Redis may reuse pages with upstream freshness signals. | Up to 60 s within the source expiry, and invalidate with the source. Checkout gets current pricing from PP. |
| Provider reviews | Reviews Redis (first page), then one indexed range scan on the provider's shard | Evicted when a review for that provider changes |
| Rating statistics for PP | Reviews Redis per provider and scope | Evicted on review create, edit or archive |
| Premium event pages | Engagement Redis | 5 min TTL, evicted on admin edit |
| App shell and assets | Browser cache | Assets immutable for one year; HTML revalidated on every visit |

A few paths are write-heavy instead. Each keeps its writes local and batched rather than adding infrastructure:

| Write-heavy path | Pattern |
|---|---|
| Commerce booking peaks around popular events | Order, payment attempt and outbox row commit in one local transaction. Relay workers use `FOR UPDATE SKIP LOCKED` to avoid claiming the same rows concurrently. A crash after publish can cause a replay, so consumers deduplicate by event ID and apply revisions per order. Kafka uses the order ID as the record key. |
| Regional Engagement suggestion fan-out | One PP reply becomes a notification for every customer who favourited the event. Notifications are inserted in multi-row batches, due jobs are claimed with `SKIP LOCKED`, and notifications older than 90 days are deleted in batches. |
| Identity session refresh | Each refresh rotates one session row. Failed-login counters and revocations stay in the session Redis, never in PostgreSQL. Expired sessions are purged nightly in batches. |

Review statistics are calculated on request and cached rather than kept as running counters, so a popular provider never becomes a contended row.

### Security controls

| Concern | Control |
|---|---|
| Session tokens | The access JWE is held in memory only. The refresh token is an `HttpOnly; Secure; SameSite=Strict` cookie scoped to `/api/auth`, rotated on use, with reuse detection by token family. Refresh and logout also require a matching `Origin` header, so a cross-site request cannot use the cookie. |
| Keys | JWE keys carry a key ID, and two keys are active during rotation, so tokens issued before a rotation stay valid until they expire. The passport encryption key is separate. All keys and service passwords are mounted as Docker secrets, not environment variables. |
| SSO (CP-REG-U01) | Authorization code flow with PKCE, `state` and `nonce`. The callback returns a one-time hand-off code; tokens never appear in a URL. |
| Account lockout (CP-LOGIN-M02) | Five failures in 60 seconds lock the account for 15 minutes. Anyone who knows an email can trigger that lock, so `/auth` is also limited per IP, and the lock email carries a one-time unlock link. |
| Avatar upload (CP-PROFILE-M01) | Size limit and content check on the file's bytes, then re-encoding to the display size. Re-encoding drops embedded metadata such as GPS location. Stored in a private bucket. `GET /customers/me` returns `avatarUrl` as a short-lived signed link, so the image is never publicly addressable. |
| Broker | Each service authenticates with SASL/SCRAM-SHA-512 over TLS and verifies the broker hostname against the squad CA. Topic ACLs limit each principal to its assigned topics. Machine 4 keeps the broker key and distributes the public CA certificate to clients. |
| Browser | TLS 1.2/1.3 at the ingress with HSTS, a CSP that limits scripts, frames and API calls to the portal and Stripe origins and allows images over HTTPS for provider photos and logos, `nosniff` and a strict referrer policy. |
| Audit | Admin event changes, logins, lockouts, refunds and cancellations are written with actor, time and outcome. Logs never contain tokens, passwords or card data. |

## 6. Contract boundaries

CP stores Provider-issued identifiers as opaque values. The [CP–PP integration decisions](CP-PP-Integration-Decisions.md) describe the partner exchanges, and the [payment design](Payment-and-Refund-Flows.md) specifies settlement behaviour and its sandbox acceptance cases. The [squad integration model](Squad-Data-Model.md) documents the shared references. The two-squad PMS contract governs cross-squad discovery, booking and the fields each squad exposes.

Sources: [Canvas Milestone 1](https://rmit.instructure.com/courses/181252/assignments/1300956), [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1), [Customer Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1), [Provider Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580395?wrap=1), [contract PR #1](https://github.com/ISYS3462-Group10HN/api-contract/pull/1).
