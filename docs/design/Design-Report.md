# RoomScanner Customer Portal • Milestone 1 design report

**Team 19 · Squad 10 · Proposed baseline for team review**

**Milestone deadline:** 4 December 2026, 18:00 Vietnam time

## 1. Scope and acceptance

RoomScanner lets customers find, book and review accommodation shared by Provider Portal (PP). Customer Portal (CP) owns customer accounts, Premium membership, event favourites and notifications, customer payment records, and provider reviews and rating calculations. PP is authoritative for catalogue, availability, reservations, receptionist decisions, stay eligibility and room discount policies. Squad 10 selected Japan and South Korea for Milestone 2. The initial demo uses Tokyo and Seoul. An account's country of residence is an independent profile field.

We target Ultimo for backend, frontend and integration. The agreed payment flow holds the customer's charge on CP's Stripe platform until PP authorises release, which also delivers the escrow bonus (CP-MONEY-U04). We will also attempt two-month favourite notification timing and full-text search, which the lecturer moved to bonus scope. The design retains applicable lower-tier features such as local activation, account lockout and booking notification. The [requirements coverage](Requirements-Coverage.md) records the required behaviours and the parts awaiting partner agreement. The [six C4 views](C4-Views.md), [Customer Portal data model](Customer-Data-Model.md) and [candidate squad data model](Squad-Data-Model.md) are open for review.

## 2. Architecture decision

Keep the existing customer team monorepo decision. A single repository keeps changes to browser code, contracts, diagrams and deployment definitions reviewable together while the services remain independently deployable.

The CP design proposes the five bounded contexts in [ADR-002](../decisions/ADR-002-customer-service-boundaries.md). Commerce owns booking coordination and payment state, Discovery owns search orchestration, and external adapters live with the use cases that own them. Keeping checkout, the payment ledger and the outbox in one Commerce database avoids a separate CP payment-service transaction during local order creation. PP and the payment provider still require reconciliation. The larger Commerce boundary means that booking and Premium can be affected by the same service failure. Review the proposed boundaries under [architecture issue #5](https://github.com/ISYS3462-Group10HN/customer/issues/5).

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

The [CP–PP integration decisions](CP-PP-Integration-Decisions.md) record PP's response, the choices adopted for CP, and the proposed wire details that still need joint confirmation.

The shared PMS is external to both portals. CP retrieves listings from the partner squad through PMS, while PP publishes eligible rooms. The squads agree how to adapt their systems and APIs, route cross-squad booking and availability requests, and authorise operations and fields. Milestone 1 evidence is a separate PMS contract, with a copy held by each squad. The [lecturer's PMS answers](https://github.com/8Knights-Squad-System-Architecture/pms-master/pull/1) record a mock option when the other squad is late.

## 4. Representative design traces

1. **Local login and recovery.** UI invokes an auth hook and service, then the Gateway selects an Identity instance through discovery. Identity resolves the route through Redis or the indexed directory, reads one shard, checks credentials and account lock, and issues the JWE and refresh token. Invalid credentials and temporary unavailability have different responses. An open breaker fails fast and probes for recovery. For SSO, the proposed flow verifies provider identity server-side. The provider callback returns the browser to a fixed SPA route with a short-lived, one-time hand-off code. The auth service exchanges that code for the CP session. Review the browser contract change in [#20](https://github.com/ISYS3462-Group10HN/customer/issues/20).
2. **Search and booking.** Discovery sends city, keyword and filters to PP and renders paginated public results. PP invalidates affected cached results on room and catalogue updates and caps their lifetime at 120 seconds. Commerce validates quantity against travellers, gets the authoritative price and Premium discount, captures the charge on CP's Stripe platform, and only then sends an idempotent booking request. PP reserves inventory pending approval without an automatic expiry. On approval PP authorises the release, and Commerce transfers the agreed amount to the hotel without a second charge. Quote expiry applies before accepted creation. An unknown outcome triggers reconciliation by order ID. For a refund, PP authorises it and owns recovery of funds already transferred. Commerce refunds the original charge and reverses any eligible hotel transfer in Stripe. It reports each result separately so PP can follow up on failed recovery even when the customer refund has completed. The customer sees the reservation status and the refund outcome separately. See the [integration decisions](CP-PP-Integration-Decisions.md#quotes-reservations-and-payment).
3. **Review.** Review eligibility comes from PP and opens on the first day of the stay. The proposed eligibility projection records the latest reservation revision and revokes eligibility on cancellation. CP checks ownership, eligibility and date, then stores provider-level Overall and subcategory scores in the provider's shard. Edits appear in subsequent on-demand aggregates. Deletion archives the review and excludes it from active reads. Repeated Kafka requests keep their correlation and query relevant shards only.
4. **Event suggestion.** An administrator manages events. Active Premium customers favourite an individual event. CP provisions both Kafka channels and sends the event and city context when suggestions are due. PP ranks up to two available providers. CP checks the current favourite, schedule version and entitlement before it sends the notification and city search link. The bonus scheduler uses the published OpenAPI cutoff in the event's local time zone and keeps the schedule on descriptive edits. Verify the published timing fixture end to end.
5. **Cross-squad discovery.** Discovery issues a broker request to PMS for published partner listings and renders only the fields authorised by the two-squad contract. The contract must define source-aware listing identifiers, booking ownership, availability freshness and behaviour when PMS is unavailable.

## 5. Quality rationale and trade-offs

| Quality | Two advantages | Two limitations and mitigation |
|---|---|---|
| Maintainability | Commerce owns all CP payment state, so checkout changes have one primary boundary. UI, hooks and service layers separate presentation changes from transport. | Commerce spans Premium and bookings, so limit shared domain policies. Multiple services increase operational effort, so version shared contracts and document ownership. |
| Extensibility | Payment and PP adapters can evolve behind ports. Headless result and action logic supports differently rendered routes. | Kafka schema changes require compatibility checks with PP. Overgeneralised hooks are hard to use, so require two concrete consumers before abstracting. |
| Resilience | Identity breaker bounds the impact of unavailable instances. Outbox and deduplication protect delivery after retries. | Machine 4 is shared infrastructure and can fail for both teams. Duplicate instances cannot read failed single-copy shards, so return controlled errors and verify recovery separately. |
| Scalability | Provider-based review sharding targets the relevant partitions, and each shard indexes its provider review list. Discovery and Reviews, the read-heavy services, scale independently from Commerce. | Popular providers and country-based account placement can skew load; add a read replica per review shard before re-sharding. Broker and gateway capacity on Machine 4 limit all services, so measure them and add a second gateway replica there first. |
| Security | JWE, short-lived sessions and revocation limit token exposure. Partner scopes and per-service data access reduce disclosure. | TLS ends at the Machine 3 ingress, so gateway, Eureka and Kafka traffic crosses the private network unencrypted. SCRAM keeps Kafka passwords off the wire, and credentials, ACLs and private addressing limit access. Restrict the network with host firewalls and add TLS listeners before any untrusted hop. Replicated entitlement and cached routes can stale, so recheck validity and version state and deny when authority cannot be established. |
| Performance | Repeated searches are served from Discovery Redis, and identical concurrent misses share one PP request, so popular searches skip the Kafka round trip. Fingerprinted frontend assets are cached for a year, so repeat visits download only the HTML shell. | Kafka round trips and sandbox capture increase checkout latency. Cache misses and multi-shard reports are slower, so measure per-hop timings and bound retries. |

### Read-heavy path

Browsing, searching and reading reviews far outnumber bookings. Each read path is designed to be answered without reaching the authoritative owner when possible:

| Read | First answer | Freshness rule |
|---|---|---|
| Search and lazy-loaded pages | Discovery Redis, keyed by normalized criteria, stay dates and cursor | 60 s TTL. Checkout re-quotes with PP, so a stale page cannot set a price or reserve a room. |
| Provider reviews | Reviews Redis (first page), then one indexed range scan on the provider's shard | Evicted when a review for that provider changes |
| Rating statistics for PP | Reviews Redis per provider and scope | Evicted on review create, edit or archive |
| Premium event pages | Engagement Redis | 5 min TTL, evicted on admin edit |
| App shell and assets | Browser cache | Assets immutable for one year; HTML revalidated on every visit |

A few paths are write-heavy instead. Each keeps its writes local and batched rather than adding infrastructure:

| Write-heavy path | Pattern |
|---|---|
| Commerce booking peaks around popular events | Order, payment attempt and outbox row commit in one local transaction. The outbox relay claims batches with `FOR UPDATE SKIP LOCKED`, so added instances never publish the same row. Kafka messages are keyed by order ID, keeping each order's events in sequence. |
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
| Broker | Each service authenticates with SASL/SCRAM-SHA-512, so its password never crosses the network, and prefixed topic ACLs confine it to its own topics. |
| Browser | TLS 1.2/1.3 at the ingress with HSTS, a CSP that admits only the portal and Stripe origins, `nosniff` and a strict referrer policy. |
| Audit | Admin event changes, logins, lockouts, refunds and cancellations are written with actor, time and outcome. Logs never contain tokens, passwords or card data. |

## 6. Review gates

- Team reviews the service ownership, C4 names, data boundaries, stack and transport described by the current baseline.
- Both portal teams agree pricing and revisions, booking outcomes, the settlement payload for releases, refunds and provider recovery, review eligibility, event transport and the real or mock path for each exchange. CP stores Provider-issued IDs as opaque values.
- Both squads agree PMS discovery and booking paths, publish copies of the same PMS contract, and align the report, data models and diagrams with it. Track the work in [issue #31](https://github.com/ISYS3462-Group10HN/customer/issues/31).
- Both teams approve the shared model and agree the exact contract revision. The existing pull request contains typed drafts. Submission evidence and approval remain pending.
- Each member provides attributable data-model work or substantial feedback, and records substantive contributions and review across the required areas.
- Authors attach versioned evidence to GitHub issues and rehearse their feature traces.

Sources: [Canvas Milestone 1](https://rmit.instructure.com/courses/181252/assignments/1300956), [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1), [Customer Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1), [Provider Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580395?wrap=1), [contract PR #1](https://github.com/ISYS3462-Group10HN/api-contract/pull/1).
