# M2 C4 views of the Customer Portal

The [reviewed M1 views](C4-Views.md) remain unchanged. For M2 the team agreed to a separate Notification Service. PR #33 provides its scaffold only; inbox/SSE, email delivery and production event contracts are not implemented or verified here. The [M2 Notification decision](../../architecture/notification-boundary.md) extends the historical [M1 service boundaries](../decisions/ADR-002-customer-service-boundaries.md).

The two container views show the Customer Portal applications and data stores. Each component view opens the named service or frontend package. The outlined frame marks its scope. Rounded symbols identify storage or the Kafka broker. External boxes show callers, adjacent containers and external systems. Arrows point from the caller, publisher or dependency to its destination, with the purpose and cross-process protocol labelled. The deployment view records machine placement separately. Application behaviour is target design unless marked **bootstrap** or **scaffold**. **Proposed** or **unresolved** marks a decision or interface still to be agreed. No view is evidence of a live deployment.

## C4 levels in this document

| C4 level | View | Relation to the M1 assessment |
|---|---|---|
| 1. System context | [System context](#system-context-supporting-view) | No, a supporting view |
| 2. Container | [Backend containers](#backend-container-diagram), [frontend containers](#frontend-container-diagram) | M2 counterpart to 2 of the assessed M1 views |
| 3. Component | [Commerce](#backend-1-commerce-service), [Regional Engagement](#backend-2-regional-engagement-service), [Room Discovery](#frontend-1-room-discovery-business-component), [headless paged results](#frontend-2-headless-paged-results) | M2 counterpart to 4 of the assessed M1 views |
| 3. Supporting components | [Identity](#backend-supporting-identity-and-profile), [Discovery](#backend-supporting-discovery), [Reviews](#backend-supporting-reviews), [Notification](#backend-supporting-notification-service) | M2 supporting views |
| Deployment | [Five machines](#deployment-ultimo-five-machines) | No, a supporting diagram and placement table |
| 4. Code | The repository folders; `architecture/CONTEXT.md` maps each container and component to its folder | No |

## System context (supporting view)

Who uses the Customer Portal and which outside systems it depends on. It is not one of the six assessed diagrams; it gives the container views a starting point.

**Key:** People and external systems are outside the portal. Boxes name software systems; rounded labels identify people.

```mermaid
flowchart TB
  accTitle: Customer Portal system context
  accDescr: People and external systems are outside the portal. Boxes name software systems; rounded labels identify people.
  CUST(["Customer<br/>Person: searches, books, pays, reviews.<br/>Premium adds events and favourites."])
  ADMIN(["Event administrator<br/>Person: manages regional events"])
  CP["Customer Portal<br/>Software system: lets customers discover rooms, book and review stays"]
  OPP["Owning Provider Portal<br/>other squad"]
  PP["Provider Portal<br/>Partner system: rooms, prices, availability,<br/>reservations, decisions, suggestions"]
  PMS["Shared PMS<br/>Proposed cross-squad catalogue,<br/>booking relay and rating exchange"]
  STRIPE["Stripe, test mode<br/>Payment provider: captures, hotel transfers,<br/>refunds and reversals (Connect)"]
  GOOGLE["Google Identity<br/>OAuth 2.0 / OpenID Connect provider for SSO"]
  MAIL["Email service<br/>Activation, booking and expiry mail"]
  IMG["Partner image hosts<br/>Room photos and provider logos at PP-supplied URLs"]

  CUST -->|"Uses · HTTPS browser"| CP
  ADMIN -->|"Manages events · HTTPS browser"| CP
  CP -->|"Search, booking, suggestions and review exchanges · Kafka"| PP
  CP -->|"Cross-squad catalogue search · Kafka"| PMS
  CP -->|"Partner quote, booking and cancellation · Kafka"| PMS
  CP -->|"Proposed partner rating exchange · Kafka"| PMS
  CP -->|"Local bookings and Premium only: capture, transfer, refund and reverse payments · HTTPS"| STRIPE
  PMS -->|"Relay owner requests · Kafka"| OPP
  PMS -->|"Replies and outcomes · Kafka"| CP
  OPP -->|"Owner replies and outcomes · Kafka"| PMS
  STRIPE -->|"Report payment outcomes · HTTPS signed webhook"| CP
  CUST -->|"Pay for local stays and Premium in hosted fields · HTTPS"| STRIPE
  CUST -->|"Pay for a shared stay on the owner's approved page · HTTPS"| OPP
  CUST -->|"Sign in with Google · HTTPS browser redirect"| GOOGLE
  CP -->|"Exchange the authorization code and verify the ID token · OIDC over HTTPS"| GOOGLE
  CP -->|"Planned transactional email delivery"| MAIL
  MAIL -->|"Deliver mail"| CUST
  CUST -->|"Load room photos and logos · HTTPS GET"| IMG
```

| External system | Owner | What CP exchanges with it | CP containers involved | Agreed in |
|---|---|---|---|---|
| Provider Portal | Partner team | Search pages, quotes, reservation requests and outcomes, release and refund decisions, event suggestions, review eligibility and statistics | Discovery, Commerce, Regional Engagement, Reviews | [api-contract](https://github.com/ISYS3462-Squad10HN/api-contract), [CP–PP decisions](CP-PP-Integration-Decisions.md) |
| Shared PMS | Both squads | Proposed partner catalogue search, quote, create, cancellation, replies and booking outcomes; review statistics | Discovery, Commerce, Reviews | Two-squad PMS contract, open in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31) |
| Stripe, test mode | Stripe | Hosted card entry, Premium and booking captures, hotel transfers, refunds and transfer reversals, signed webhooks | SPA, ingress, gateway, Commerce | Customer Portal OpenAPI, `/webhooks/payments/stripe`; [payment flow](Payment-and-Refund-Flows.md) |
| Google Identity | Google | OAuth 2.0 authorization code and OIDC ID token for SSO sign-in and sign-up | SPA, ingress, gateway, Identity | Customer Portal OpenAPI, `/auth/sso/{provider}` |
| Email service | SMTP relay chosen at deployment | Activation, booking confirmation, notification and Premium expiry mail | Notification (M2 scaffold); policy stays with Identity, Commerce and Regional Engagement | [Requirements coverage](Requirements-Coverage.md) |
| Partner image hosts | PP and PMS | Room photos and provider logos at the URLs in search results | SPA | Customer Portal OpenAPI, `logoUrl` |

## Backend container diagram

The boundary covers the CP backend and its supporting infrastructure. Provider Portal, PMS, Stripe, Google and the mail service are external systems. The shared Kafka connection shows the proposed Ultimo path with a contract-compatible mock for gaps in the real Provider service. Each Spring Boot service registers and sends heartbeats to Eureka over HTTP with credentials.

**Key:** The outline is the backend scope; rounded stores and brokers are infrastructure. Placement and replicas are in the deployment view.

```mermaid
flowchart TB
  accTitle: Customer Portal backend containers
  accDescr: The outline is the backend scope; rounded stores and brokers are infrastructure. Placement and replicas are in the deployment view.
  WEB["CP frontend<br/>Nginx ingress and web server"]
  subgraph CP["Customer Portal backend"]
    GW["API gateway<br/>Spring Cloud Gateway<br/>JWE check, rate limit, login circuit breaker,<br/>health-checked load balancing"]
    SD["Service registry<br/>Eureka, credentials required"]
    ID["Identity and Profile service<br/>Spring Boot"]
    DS["Discovery service<br/>Spring Boot"]
    CO["Commerce service<br/>Spring Boot"]
    EN["Regional Engagement service<br/>Spring Boot"]
    RV["Reviews service<br/>Spring Boot"]
    NOTI["Notification service<br/>Spring Boot, M2 scaffold on 8086"]
    K[("Kafka broker<br/>KRaft, SCRAM-SHA-512 over TLS, topic ACLs")]
    IDDB[("Account directory + account shards A and B<br/>PostgreSQL")]
    SEC[("Session Redis, owned by Identity<br/>revoked JWE IDs, login failures")]
    IDR[("Identity route Redis<br/>email-to-shard routes")]
    DSR[("Discovery Redis<br/>search pages, Kafka replies")]
    DSD[("Discovery DB<br/>PostgreSQL, listing-source map")]
    COR[("Commerce Redis<br/>short-lived Kafka replies")]
    ENR[("Engagement Redis<br/>Premium event pages")]
    RVR[("Reviews Redis<br/>statistics, first review page")]
    COD[("Commerce DB<br/>PostgreSQL")]
    END[("Engagement DB<br/>PostgreSQL")]
    NDB[("Notification DB<br/>PostgreSQL, inbox and delivery attempts")]
    NRED[("Notification Redis<br/>evicting cache only")]
    RVD[("Review shards 1 and 2 + archive<br/>PostgreSQL")]
    OBJ[("Avatar storage<br/>MinIO")]
  end
  PP["Local Provider Portal"]
  PMS["Shared PMS<br/>Listing Search, Booking Relay<br/>and proposed Rating Sharing"]
  OK[("Owning squad Kafka broker")]
  OPP["Owning Provider Portal<br/>other squad"]
  STRIPE["Stripe test mode"]
  GOOGLE["Google identity"]
  MAIL["Email service"]

  WEB -->|"Forward /api requests and streams · REST, SSE over private HTTP"| GW
  STRIPE -->|"Signed payment webhook · HTTPS to ingress, forwarded on /api"| WEB
  GW -->|"Find healthy instances · Eureka HTTP"| SD
  GW -->|"Route portal requests · REST"| ID & DS & CO & RV
  GW -->|"Forward original body and signature for Commerce verification · HTTP"| CO
  GW -->|"Route event and favourite requests · REST"| EN
  GW -->|"Proposed inbox requests and live stream · REST/SSE"| NOTI
  GW -->|"Check token revocation, read-only ACL · Redis"| SEC
  ID & DS & CO & EN & RV -->|"Publish and consume · Kafka"| K
  ID & CO & EN -->|"Proposed delivery intents/events · Kafka"| K
  K -->|"Proposed delivery intents · Kafka"| NOTI
  ID & DS & CO & EN & RV & NOTI -->|"Register, heartbeat and report instance status · Eureka HTTP"| SD
  ID -->|"Route and persist accounts · JDBC"| IDDB
  ID -->|"Track login failures and revoke sessions · Redis"| SEC
  ID -->|"Cache shard routes · Redis"| IDR
  ID -->|"Store processed avatars · S3 API"| OBJ
  DS -->|"Cache search pages and Kafka replies · Redis"| DSR
  DS -->|"Record listing origin for cross-squad booking · JDBC"| DSD
  CO -->|"Cache Kafka replies · Redis"| COR
  EN -->|"Cache event pages · Redis"| ENR
  RV -->|"Cache statistics and first review page · Redis"| RVR
  CO -->|"Store orders and payments · JDBC"| COD
  EN -->|"Store events, favourites and suggestion jobs · JDBC"| END
  NOTI -->|"Persist inbox/read state and delivery attempts · JDBC"| NDB
  NOTI -->|"Optional transient fan-out/cache · Redis"| NRED
  RV -->|"Store, archive and aggregate reviews · JDBC"| RVD
  PP -->|"Exchange portal requests and outcomes · Kafka"| K
  K -->|"Discovery catalogue, Commerce booking requests and proposed aggregate rating exchange · Kafka"| PMS
  PMS -->|"Catalogue and booking replies and outcomes · Kafka"| K
  PMS -->|"Relay owner requests and proposed rating snapshots · Kafka"| OK
  OK -->|"Deliver requests and proposed rating · Kafka"| OPP
  OPP -->|"Owner replies and outcomes · Kafka"| OK
  OK -->|"Deliver owner replies and outcomes · Kafka"| PMS
  CO -->|"Process local stays and Premium only · HTTPS"| STRIPE
  ID -->|"Verify Google identity · OpenID Connect over HTTPS"| GOOGLE
  NOTI -->|"Proposed transactional mail transport · SMTP"| MAIL
```

| Container | Responsibility | Technology | Talks over |
|---|---|---|---|
| API gateway | Single entry point. Checks the JWE and revocation, applies rate limits, and routes `lb://` requests to instances discovered in Eureka. The load balancer refreshes instances every 5 s and skips any whose readiness check fails (BE-U07). Opens the breaker when no Identity instance is healthy | Spring Cloud Gateway, Spring Cloud LoadBalancer, Resilience4j | REST, SSE |
| Service registry | Maintains the list of healthy instances. Services authenticate to register and send heartbeats. The gateway authenticates to look up routes. | Eureka | HTTP |
| Identity and Profile | Registration, activation, login, SSO, sessions, lockout, profile, shard routing and moves, avatars | Spring Boot | REST in, Kafka out |
| Discovery | Requests search pages from PP and published partner listings from PMS. Combines identical in-flight requests and caches pages where upstream freshness and invalidation are available. Records which squad and portal own each PMS listing so a booking reaches the right owner | Spring Boot | REST in, Kafka to PP and PMS |
| Commerce | Premium purchase and expiry, checkout, payment outcomes, cancellations and booking history | Spring Boot | REST in, Kafka to local PP, proposed PMS Booking Relay and internal services; HTTPS to Stripe |
| Regional Engagement | Events, favourites, suggestion eligibility and timing; hands off eligible delivery intents | Spring Boot | REST in, Kafka to PP and internally |
| Notification (M2 scaffold) | Inbox, read state, SSE, channel delivery, retries and deduplication. No public routes or live relay in bootstrap. | Spring Boot | Proposed REST/SSE in, Kafka in, SMTP out |
| Reviews | Reviews, archive, feedback options, statistics for PP and the PMS | Spring Boot | REST in, Kafka to PP and PMS |
| Kafka broker | Carries asynchronous inter-service events and partner messages. Each service authenticates with its own principal and topic ACLs. Services authenticate with SASL/SCRAM-SHA-512 over TLS and verify the broker hostname against the squad CA. TLS encrypts messages between machines. The bootstrap admin uses SASL/PLAIN over TLS to create topics, ACLs and SCRAM users. | Apache Kafka | Kafka |
| Redis instances | One per service, each password-protected on a private network (BE-U03). The session instance is dedicated to JWE revocation and lockout counters (CP-LOGIN-M04). Identity owns it. The gateway reads it through a read-only ACL user so that every request can be rejected without an extra Identity call. If the session instance is unreachable, the gateway fails closed: it returns a controlled 503 and never accepts a token it cannot check (CP-LOGIN-U06). | Redis | Redis protocol |

### Redis cache entries (BE-M08)

| Owner | Cached data | Access path | Expiry or invalidation |
|---|---|---|---|
| Identity session | Revoked JWE ID; failed-login counter per account | Gateway on every authenticated request; Identity at login | Revocation entry until the token's `exp`. Counter window 60 s, lock 15 min. |
| Identity routes | Keyed hash of email → shard ID | Email login and profile reads | Deleted when the account migrates. A miss falls back to the indexed directory. |
| Discovery search | Result page keyed by the upstream source and normalized country, market code, dates, quantity, categories, room types, amenities, keyword and cursor | Searches and lazy-loaded pages (CP-SEARCH-M02) | Up to 60 s, capped by upstream expiry and subject to upstream invalidation. Until those signals are available, combine identical in-flight requests. Checkout requests current pricing from PP. |
| Discovery, Commerce replies | Correlated Kafka replies by request ID | Adapter waiting on a reply; retries with the same ID | 120 s TTL |
| Engagement | Premium event list and detail pages | Premium customers browsing events | 5 min TTL, evicted on any admin edit to the event |
| Notification | Optional transient delivery view or fan-out state | Notification only; PostgreSQL is authoritative for inbox and delivery attempts | Bounded TTL; replay from PostgreSQL |
| Reviews | Statistics per provider and request scope; first page of each provider's active reviews | PP statistic requests; customers opening a provider | Evicted on create, edit or archive of a review for that provider |

### Internal Kafka topics

| Topic | Producer | Consumers | Why |
|---|---|---|---|
| `roomscanner.cp.commerce.booking` | Commerce | Reviews | Newest hotel state of each booking, for review eligibility. The consumer is not built yet. |
| `cp.commerce.booking-events` | Commerce | Engagement (existing baseline) | Under the M2 split, Notification owns delivery; confirm the delivery-intent contract before changing consumers. |
| `roomscanner.cp.event.entitlement.request` / `roomscanner.cp.commerce.entitlement.reply` | Engagement (request); Commerce (reply) | Commerce (request); Engagement (reply) | Current Premium period, asked for each protected event or favourite request |
| `cp.commerce.membership-events` | Commerce | Identity | Premium started or expired, for the profile view. Not implemented; Engagement asks Commerce instead. |
| `cp.identity.contact.request` / `.reply` | Engagement (existing request publisher); Identity (reply publisher) | Identity (requests); Engagement (replies) | Baseline contact lookup; not implemented by #33. Any move to Notification requires versioned contract and narrow PII access. |
| Proposed delivery intents (topic names and schemas pending review) | Identity, Commerce, Regional Engagement | Notification | Transactional and in-app delivery after the originator has applied its own policy. Not part of the existing contract. |

## Frontend container diagram

The frontend has three containers. The HTTPS ingress terminates TLS and routes to the static web server, which serves the bundle and forwards `/api` to the gateway. See the deployment view for replicas and placement. The SPA executes in the user's browser. The shell, API and planned SSE use the same portal origin. Google sign-in, Stripe hosted fields, and provider image hosting are intentional external connections.

**Key:** The outline distinguishes the browser app and web containers from the gateway and outside systems. Placement and replicas are in the deployment view.

```mermaid
flowchart TB
  accTitle: Customer Portal frontend containers
  accDescr: The outline distinguishes the browser app and web containers from the gateway and outside systems. Placement and replicas are in the deployment view.
  U(["Person: customer or event administrator"])
  subgraph FE["Customer Portal frontend"]
    ING["HTTPS ingress<br/>nginx, TLS 1.2/1.3,<br/>sets HSTS, CSP and other security headers"]
    NG["Static web server<br/>nginx, unprivileged,<br/>serves the bundle and proxies /api"]
    SPA["Browser application<br/>React, TypeScript, Vite<br/>feature packages: identity, discovery, booking,<br/>membership, events, reviews, notifications"]
  end
  GW["CP API gateway"]
  NOTI["Notification service<br/>M2 scaffold"]
  GOOGLE["Google Identity<br/>sign-in page"]
  STRIPE["Stripe Checkout and Elements"]
  OWNERPAGE["Room owner's payment page · shared checkout gated"]
  CDN["Provider image hosting<br/>room images and logos"]

  U -->|"Uses the application in a browser"| SPA
  SPA -->|"Load the app and browse public search · same-origin HTTPS"| ING
  SPA -->|"Call protected APIs · same-origin HTTPS and JWE bearer"| ING
  SPA -->|"Open planned live updates · HTTPS fetch with JWE bearer"| ING
  ING -->|"Forward requests to the static web server · HTTP"| NG
  NG -->|"Forward /api requests and streams · REST, SSE over private HTTP"| GW
  GW -->|"Proposed customer-scoped inbox and live updates · REST/SSE"| NOTI
  SPA -->|"Follow the authorization URL from the gateway · HTTPS browser redirect"| GOOGLE
  GOOGLE -->|"Return the authorization code to the SSO callback · HTTPS browser redirect"| ING
  SPA -->|"Pay for local stays and Premium · HTTPS"| STRIPE
  SPA -->|"Open approved shared payment link · HTTPS redirect"| OWNERPAGE
  OWNERPAGE -->|"Return to registered origin, payment unverified · HTTPS redirect"| ING
  STRIPE -->|"Send signed payment webhook · HTTPS"| ING
  SPA -->|"Load room photos and logos · HTTPS GET"| CDN
```

| Container | Responsibility | Technology |
|---|---|---|
| HTTPS ingress | Terminates TLS, adds HSTS, CSP, `nosniff` and referrer-policy headers, and balances the web containers | nginx |
| Static web server | Serves the bundle, falls back to `index.html` for client routes, forwards `/api` to the gateway and retries an eligible request once when the gateway is unreachable | nginx (unprivileged) |
| Single-page app | All screens. Each feature package keeps UI, hooks and services in separate files. The session (access token, customer, role) lives in a Zustand store in memory, never in localStorage; the refresh token is an HttpOnly cookie the app cannot read. Server data is cached by TanStack Query | React, TypeScript, Vite, Zustand, TanStack Query |

Avatars stay in a private bucket. The profile response's `avatarUrl` is designed as a short-lived signed link for the customer's own image. The serving route must keep the MinIO endpoint private; the bootstrap does not expose avatar reads. Card details go straight from the browser to Stripe's iframe, so they never touch CP. The CSP allows only Stripe's script, frame and API origins beyond the portal's own.

## Deployment (Ultimo, five machines)

This is the target placement. A successful single-host Compose smoke does not verify deployed inter-VM traffic, failover, or the shared PMS.

**Key:** Each outlined group is a VM; boxes inside are workload instances or grouped stores. Proposed routes are not deployed.

```mermaid
flowchart LR
  accTitle: Customer Portal target Ultimo deployment
  accDescr: Each outlined group is a VM; boxes inside are workload instances or grouped stores. Proposed routes are not deployed.
  BROWSER["Customer browser / React SPA"]
  EXTERNAL["Google Identity, Stripe and provider image hosts"]
  MAIL["External SMTP relay"]
  PP["Local Provider Portal"]
  OWNER["Owning squad broker and Provider Portal"]
  subgraph VM3["VM 3 · Frontend"]
    EDGE["Nginx HTTPS ingress"]
    WEB1["Static Nginx replica 1"]
    WEB2["Static Nginx replica 2"]
    EDGE -->|"Forward web traffic to either replica · HTTP"| WEB1 & WEB2
  end
  subgraph VM4["VM 4 · Infrastructure"]
    GW["Spring Cloud Gateway"]
    ER["Eureka"]
    K[("Squad Kafka")]
  end
  subgraph VM1["VM 1 · Backend A"]
    A["Identity 1, Discovery, Commerce, Reviews 1"]
    AD[("PostgreSQL, session and service caches")]
    A -->|"Read and write service-owned databases and caches · JDBC or Redis"| AD
  end
  subgraph VM2["VM 2 · Backend B"]
    B["Identity 2, Regional Engagement, Reviews 2"]
    BD[("PostgreSQL, service caches and MinIO")]
    N["Notification Service scaffold · private 8086"]
    ND[("Notification database and cache")]
    B -->|"Read and write service-owned stores · JDBC, Redis or S3 API"| BD
    N -->|"Planned persistence and fan-out"| ND
  end
  subgraph VM5["VM 5 · Shared PMS"]
    PMS["PMS service"]
    PD[("PMS database")]
    PMS -->|"Persist PMS-owned records"| PD
  end
  BROWSER -->|"Portal and /api · HTTPS"| EDGE
  BROWSER -->|"External integrations · HTTPS"| EXTERNAL
  WEB1 & WEB2 -->|"Private /api proxy"| GW
  GW -->|"Look up instances · Eureka HTTP"| ER
  A & B & N -->|"Register and heartbeat · Eureka HTTP"| ER
  GW -->|"Private REST routes"| A & B
  GW -->|"Proposed inbox and SSE routes · private HTTP"| N
  A & B -->|"Application events · Kafka TLS/SCRAM"| K
  K -->|"Deliver proposed Notification intents · Kafka"| N
  K -->|"Deliver local catalogue and booking requests · Kafka"| PP
  PP -->|"Publish local catalogue replies and booking outcomes · Kafka"| K
  K -->|"Deliver cross-squad search and booking requests · Kafka"| PMS
  PMS -->|"Publish catalogue replies, quotes and booking outcomes · Kafka"| K
  PMS -->|"Relay booking requests through the owning squad broker · Kafka"| OWNER
  OWNER -->|"Return owner quotes and outcomes through its broker · Kafka"| PMS
  N -->|"Proposed transactional mail · SMTP"| MAIL
```

| Machine | Runs |
|---|---|
| 1. Backend A | Identity instance 1, Discovery, Commerce, Reviews instance 1, account shard A, review shard 1, Commerce DB, Discovery DB, session Redis, Discovery, Commerce and Reviews Redis |
| 2. Backend B | Identity instance 2, Regional Engagement, Reviews instance 2, account directory, account shard B, review shard 2, Engagement DB, Identity route Redis, Engagement Redis, MinIO; M2 Notification Service scaffold (8086), own PostgreSQL database and Redis cache |
| 3. Frontend | HTTPS ingress and two static web containers. The SPA executes in the browser. |
| 4. Infrastructure, shared with PP | Kafka, API gateway, Eureka service registry (`infra/service-registry`), and a PP test fixture when used for local validation |
| 5. PMS, shared across squads | PMS service and its database |
| Outside the five machines | The customer's browser running the SPA, Stripe test mode, Google Identity, the SMTP relay and partner image hosts, reached over the public internet. Stripe webhooks and the Google callback arrive through the Machine 3 HTTPS ingress. |

Every service, database and cache runs in Docker, one Compose stack per machine. The two Identity and Reviews instances sit on different machines, to tolerate instance failures when the relevant databases, directory and cache are reachable. Machine 4 is a single point of failure for Kafka and the gateway. The reactive gateway scales first by a second replica on Machine 4 behind the web proxy, without moving it off the machine DEP-U04 assigns.



## Component naming and direction

The assessed diagrams open Commerce, Regional Engagement and two frontend packages. Supporting views open the other business containers. Adjacent containers and external systems stay outside each component boundary.

Backend application services use `<Domain><UseCase>Service` names (for example `BookingCheckoutService`), live under the module’s `application` package and own use-case sequencing. HTTP controllers, schedulers and inbound Kafka listeners delegate to a named application service; independent policy types use `Policy`, and outbound interfaces use `Port` with transport implementations named `Adapter`. Commerce's `CommerceStore` and `OwnerQuotes` are deliberate exceptions: they are named for the capability the application needs, because renaming them would ripple through the stacked M2 branches; new outbound interfaces still end in `Port`. `Repository` names identify persistence boundaries. Arrow direction follows the initiating call or delivered message. Frontend hooks are `use<Behaviour>`, typed domain service modules use `<domain>Service`, and shared state stays separate.

The direct arrows to Provider Portal in the component views are logical publisher-to-consumer relationships. Their transport remains Kafka; they do not introduce a direct HTTP connection. Broker placement is shown in the backend container and deployment views.

## Backend 1: Commerce service

Handles Premium purchase, checkout, cancellation and booking history. External system: Stripe sandbox (Connect). Partner: Provider Portal; the proposed cross-squad path uses shared PMS Booking Relay. For a local booking, Commerce captures the customer's payment before requesting the reservation. Local PP holds inventory while awaiting receptionist approval and authorises the release or refund. Commerce executes the authorised action, including any eligible Stripe transfer or reversal, and reports the customer refund and provider recovery outcomes separately. For a partner PMS booking, the booking owner alone collects payment and executes any customer refund. The requesting CP stores the correlation and projects the owner's status into Trips. It can relay an authorised cancellation request, but never captures, refunds, transfers or reverses funds for that partner order. `OUTCOME_UNKNOWN` remains pending. This ownership boundary is set by [PMS #14](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/14); [PMS Part 4 (#16)](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/16) merged at `bda8dc2` and defines the wire protocol and recovery. Reciprocal runtime integration is not yet verified.

**Implementation status (M2 demo).** `StripePaymentAdapter` runs when a Stripe test-mode key is configured; otherwise the local fixture ledger stands in. It captures and looks up booking and Premium payments and refunds local bookings using Stripe's built-in test payment methods, keyed by the payment attempt for idempotency, and refuses live keys. With a matching publishable key, Checkout and Premium show Stripe's Payment Element: the browser sends Commerce only a one-time confirmation token, and after a 3-D Secure check Commerce reads the result from Stripe. Commerce records each card attempt before contacting Stripe, so a retry looks up the earlier charge instead of charging again; only when Stripe refuses the token before creating any payment is the attempt freed for fresh card details. Connect transfers and reversals are not built yet, so provider release stays pending rather than being simulated. The CSP described in the container view is not configured yet.

**Signed-in checkout (local demo).** The web client uses Phong’s existing Identity sessions. The gateway validates the access token and checks session and token revocation in Identity Redis. It returns 503 if that check is unavailable. It replaces caller-supplied identity headers, removes the bearer token and forwards the verified customer ID with a private gateway credential. Commerce verifies that credential before serving the customer. The Stripe callback uses signature verification independently. Gateway rate limiting and circuit breaking remain deployment requirements.

**Partner relay and reply cache (M2 demo).** Partner PMS requests and replies travel over Kafka as outbox pointers on `roomscanner.cp.commerce.local`. The fixture consumer commits its own inbox receipt together with the reply it produces, so a crash between the owner's change, the reply and the acknowledgement cannot lose or repeat a step. `ReplyCache` (Commerce Redis, key `commerce:reply:<correlation>`, 120 s TTL) is checked once per HTTP attempt. A cached reply can satisfy a retry before polling Postgres. It is filled only after the reply's receipt commits. Postgres stays authoritative: a Redis miss or outage falls back to the outbox and never fails a request.

**Data health checks.** The demo Compose stack has health checks for PostgreSQL, Redis, Kafka and Commerce. `verification/commerce-data.ps1` checks database isolation, Redis authentication and successful Kafka publication and consumption against the running demo.

**Local Kafka rehearsal.** `CommerceOutboxKafkaAdapter` publishes durable event IDs on `roomscanner.cp.commerce.local`. The Provider Portal fixture processes booking and cancellation requests and sends outcomes through the same broker. `PartnerFixtureRelay` handles simulated PMS quote, create, cancellation, booking and funds updates. Its requests and replies share a correlation ID and the room or order key. Commerce records the time it received a cancellation before queueing it. The partner retains payment and refund ownership. The mocks share one process and a local database. The external topics and separate principals in the target design still require partner verification.

**Local booking recovery (M2 demo).** Before publishing a paid booking create, Commerce records the dispatch attempt in PostgreSQL. If no receipt arrives within 30 seconds, the relay checks the simulated Provider Portal by order ID. This check reads the fixture database directly. A known booking or terminal rejection suppresses another create. The separate outcome event supplies the authoritative decision. An unknown result or unavailable lookup allows a retry with the same event ID and never authorises a refund. The live request and reply topics for [cpQueryBookingStatus](https://github.com/ISYS3462-Squad10HN/api-contract/blob/77f6065/API%20contracts/customer-provider.asyncapi.yaml#L210) remain outside the fixture.

**Shared PMS recovery.** The local Provider Portal lookup does not apply to partner stays. The [PMS plan](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/0ebe479/design-rationales/01-pms-plan.md#L113) requires a same-key retry and an authoritative booking outcome. A bare missing-booking response cannot by itself release funds or trigger a refund. Partner payment ownership is unchanged.

**Payment evidence.** Booking declines persist only a safe contract category for replay. A release and a refund cannot share an owner decision ID, even across bookings. A reversal can reuse its refund ID.

**Refund recovery.** `SettlementService` checks pending customer refunds every 30 seconds. The Stripe adapter looks up the original PaymentIntent and refund action ID. Commerce checks the account, amount, currency and any recorded refund reference before applying a final status. Missing evidence keeps the refund pending. Recovery never sends another refund.

**Premium activation.** Commerce records a successful card response against the original attempt. Only the verified payment success webhook grants the annual entitlement. Duplicate callbacks use the inbox receipt and payment state to prevent a second activation.

**Key:** The outline is the Commerce container. Kafka partner arrows represent logical exchanges through the squad broker.

```mermaid
flowchart TB
  accTitle: Customer Portal Commerce components
  accDescr: The outline is the Commerce container. Kafka partner arrows represent logical exchanges through the squad broker.
  STRIPE["Stripe test mode"]
  IN["Machine 3 HTTPS ingress / web proxy"]
  GW["API gateway"]
  PP["Local Provider Portal"]
  PMS["Shared PMS Booking Relay"]
  K[("Squad Kafka")]
  EN["Regional Engagement service"]
  NO["Notification Service (M2 scaffold)"]
  DB[("Commerce DB")]
  subgraph C["Commerce service"]
    BC["BookingController · REST"]
    MC["MembershipController · REST"]
    WH["StripeWebhookController · signature on raw body"]
    CK["BookingCheckoutService · application"]
    CN["BookingCancellationService · application"]
    MS["PremiumMembershipService · application"]
    PAY["BookingPaymentService · application"]
    OH["BookingOutcomeService · application"]
    PA["StripePaymentAdapter · PaymentPort"]
    PMA["PmsBookingKafkaAdapter · request/reply and outcomes"]
    PPA["ProviderPortalBookingKafkaAdapter · request/reply and decisions"]
    REPO["CommerceRepository · orders, payments, memberships, inbox and outbox"]
    OB["CommerceOutboxKafkaAdapter"]
    EXP["MembershipExpiryScheduler"]
  end

  STRIPE -->|"POST /api/webhooks/payments/stripe · HTTPS"| IN
  IN -->|"Forward signature header and original body · private HTTP"| GW
  GW -->|"Route webhook without customer JWE; preserve Stripe-Signature and raw body · REST"| WH
  GW -->|"Authenticated portal calls · REST"| BC & MC
  BC -->|"Begin checkout with stable idempotency key"| CK
  BC -->|"Request cancellation"| CN
  MC -->|"Start Premium purchase"| MS
  WH -->|"Verify provider event before reconciling booking payment"| PAY
  WH -->|"Verify provider event before reconciling Premium payment"| MS
  CK -->|"Find authoritative quote for local owner"| PPA
  CK -->|"Find authoritative quote for cross-squad owner"| PMA
  CK -->|"Persist order and accepted quote"| REPO
  CK -->|"Start persisted payment for local checkout only"| PAY
  CK -->|"Expire unsent claims only; require fresh acceptance"| REPO
  PAY -->|"Commit verified pre-expiry capture and queue booking atomically"| REPO
  PAY -->|"Capture once; look up original attempt on uncertainty"| PA
  PAY -->|"Transfer, refund or reverse as authorised"| PA
  CN -->|"Request local cancellation"| PPA
  CN -->|"Request cross-squad cancellation"| PMA
  CN -->|"Record cancellation intent"| REPO
  MS -->|"Start or reconcile Premium payment"| PA
  MS -->|"Commit entitlement or expiry and outbox event; delivery intent pending contract"| REPO
  EXP -->|"Expire when due"| MS
  PPA -->|"Quote, reserve or cancel · Kafka"| PP
  PP -->|"Correlated replies and booking decisions · Kafka"| PPA
  PMA -->|"Quote, create with owner session or cancel · Kafka"| PMS
  PMS -->|"Replies, booking decisions and versioned funds outcomes · Kafka"| PMA
  PPA -->|"Map and hand off asynchronous PP decisions"| OH
  PMA -->|"Map and hand off partner outcomes"| OH
  OH -->|"Apply local settlement authorisation only"| PAY
  OH -->|"Persist definitive outcomes and owner-reported partner payment/refund status; notify only on confirmation"| REPO
  PA -->|"Use stable provider idempotency keys · HTTPS"| STRIPE
  REPO -->|"Read/write records · JDBC"| DB
  OB -->|"Read outbox and record publication"| REPO
  OB -->|"Dispatch committed local booking command"| PPA
  OB -->|"Dispatch authorised partner relay command, never CP payment"| PMA
  OB -->|"Publish booking/membership events and proposed delivery intents · Kafka"| K
  K -->|"Deliver booking events and Premium answers · Kafka"| EN
  K -->|"Proposed delivery intent for confirmed booking or expiry · Kafka"| NO
```

| Component | Layer and responsibility |
|---|---|
| BookingController, MembershipController | Inbound REST. Validate request shape, derive the customer from authentication and accept the idempotency key. |
| StripeWebhookController | Inbound provider REST. Verify the required `Stripe-Signature` against the untouched body before delegating a parsed event. The public operation is `POST /api/webhooks/payments/stripe` (OpenAPI server base `/api` plus the operation path); it does not use customer bearer authentication. Application services persist provider event IDs to make duplicate callbacks safe. |
| BookingCheckoutService, BookingCancellationService | Application. Enforce party/room limits, persist the accepted authoritative quote, select local PP or PMS by listing owner, and coordinate the relevant cancellation. |
| BookingPaymentService | Application. For local checkout, persist the attempt before calling the processor. Queue the reservation only if verified processor capture time is strictly before quote expiry. Reconcile uncertain or late results against the original order without automatically charging or refunding. Local PP authorises eligible settlement; this service never moves funds on PMS orders. |
| BookingOutcomeService | Application. Deduplicate and order local PP decisions and PMS outcomes; keep `OUTCOME_UNKNOWN` pending. Hand only local, authorised settlement to the payment workflow; project partner outcomes without a CP processor call. |
| PremiumMembershipService, MembershipExpiryScheduler | Application and scheduling adapter respectively. Commerce owns entitlement and expiry; the delivery of an expiry message moves to Notification only under the reviewed M2 contract. |
| ProviderPortalBookingKafkaAdapter, PmsBookingKafkaAdapter | Partner transport for correlated request/reply, retry/reconciliation and asynchronous decisions; listeners delegate business outcomes to BookingOutcomeService. Both use Kafka, not direct HTTP. |
| StripePaymentAdapter, CommerceRepository, CommerceOutboxKafkaAdapter | Outbound payment SDK, JDBC persistence and durable event publication respectively. |

In the [local rehearsal](../../verification/commerce-demo.md), Commerce uses the fixture ledger by default. The optional Stripe test overlay gives Commerce outbound HTTPS access. Stripe CLI forwards signed payment success events to the local gateway. For direct events without a Connect account, Commerce retrieves the original intent in the configured test account and checks the attempt, amount, currency and capture time. For automatically captured test payments, the timestamp of the captured charge’s balance transaction bounds completion. Missing evidence or an ambiguous second at quote expiry keeps the order in reconciliation. Commerce checks due attempts oldest first, using the known processor reference or the original attempt ID. An empty lookup does not prove failure. A verified late capture stays on the original order for settlement review. Premium starts at verified capture time, not callback delivery time.

The PMS path is a target design, not proof of a deployed integration. Discovery reads the shared catalogue; Commerce reaches the owning squad through Booking Relay. The merged [owner-collection decision](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/14) governs payment ownership; the M1 requester-collection proposal is historical. Match the final wire revision, session replacement, refund reconciliation and real partner tests before enabling this route ([#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203)). The current browser contract's requester-payment example must not be used for a partner order.

## Backend 2: Regional Engagement service

Regional Engagement owns events, favourites, suggestion timing and eligibility, not customer inbox or message transport under the agreed M2 split. CP provisions the suggestion topics; the optional scheduler defers work to the published two-month cutoff, and PP returns up to two ranked available providers. Verify timing under #1.

**Key:** The outline is the Engagement container. Kafka partner arrows use the squad broker; delivery intents are proposed.

```mermaid
flowchart TB
  accTitle: Customer Portal Regional Engagement components
  accDescr: The outline is the Engagement container. Kafka partner arrows use the squad broker; delivery intents are proposed.
  GW["API gateway"]
  PP["Provider Portal"]
  DB[("Engagement DB")]
  CACHE[("Engagement Redis")]
  CO["Commerce service"]
  K[("Squad Kafka")]
  NO["Notification Service (M2 scaffold)"]
  subgraph E["Regional Engagement service"]
    EC["EventController · REST"]
    FC["FavouriteController · REST"]
    ES["RegionalEventManagementService · application"]
    FS["EventFavouriteService · application"]
    EP["PremiumEligibilityPolicy"]
    SCH["FavouriteSuggestionScheduler"]
    JS["FavouriteSuggestionSchedulingService · application"]
    OUT["SuggestionOutboxKafkaAdapter"]
    SC["ProviderSuggestionKafkaAdapter · reply listener"]
    SS["ProviderSuggestionEligibilityService · application"]
    PE["KafkaPremiumEntitlements · question and answer"]
    REPO["EngagementRepository"]
    CA["EventPageCacheAdapter"]
  end
  GW -->|"REST · event CRUD"| EC
  GW -->|"REST · favourites"| FC
  EC -->|"List or maintain events"| ES
  FC -->|"Add/remove favourite"| FS
  ES & FS -->|"Validate role or Premium policy"| EP
  EP -->|"Ask for the current Premium period"| PE
  ES -->|"Persist event and update page cache"| REPO & CA
  FS -->|"Persist favourite; schedule or supersede permitted job"| REPO & JS
  ES -->|"Reschedule on relevant event edits"| JS
  SCH -->|"Claim due work and coordinate durable request"| JS
  JS -->|"Record due job and outbox request"| REPO
  OUT -->|"Read and update outbox"| REPO
  OUT -->|"Publish suggestion request · Kafka"| PP
  PP -->|"Correlated ranked suggestions · Kafka"| SC
  SC -->|"Delegate mapped result with correlation ID"| SS
  SS -->|"Check active membership, current favourite and schedule"| EP & REPO
  SS -->|"Record permitted delivery intent in outbox"| REPO
  OUT -->|"Proposed notification intent · Kafka"| K
  K -->|"Proposed intent consumption · Kafka"| NO
  PE <-->|"Premium question and answer · Kafka"| K
  K <-->|"Premium question and answer · Kafka"| CO
  REPO -->|"Persist events, favourites, jobs and producer outbox · JDBC"| DB
  CA -->|"Cache event pages · Redis"| CACHE
```

| Component | Responsibility |
|---|---|
| EventController, FavouriteController | REST entry points for event management/reading and favourites. |
| RegionalEventManagementService, EventFavouriteService | Apply role and Premium policy, persist events and favourites, and coordinate changes to jobs/cache. |
| FavouriteSuggestionScheduler, FavouriteSuggestionSchedulingService | Trigger and coordinate due jobs, persist requests before publication, retain stable retry keys. |
| ProviderSuggestionKafkaAdapter, ProviderSuggestionEligibilityService | Correlate replies, recheck current eligibility and emit a proposed delivery intent only when still allowed. |
| KafkaPremiumEntitlements | Ask Commerce for the customer's current Premium period and refuse access when no certain answer arrives. Keep no copy. |
| SuggestionOutboxKafkaAdapter, EngagementRepository, EventPageCacheAdapter | Publish durable requests/intents and keep data and caches within Regional Engagement's boundary. |

## Backend supporting: Identity and Profile

**Key:** The outline is the Identity container. The contact exchange is baseline design, not bootstrap wiring.

```mermaid
flowchart TB
  accTitle: Customer Portal Identity and Profile components
  accDescr: The outline is the Identity container. The contact exchange is baseline design, not bootstrap wiring.
  GW["API gateway"]
  GOOGLE["Google Identity"]
  K[("Squad Kafka")]
  DIR[("Directory and account shards")]
  SESSION[("Identity session Redis")]
  ROUTE[("Identity route cache")]
  OBJ[("Private avatar object store")]
  subgraph I["Identity and Profile service"]
    AC["AccountController · REST"]
    AU["AuthenticationController · REST and OIDC callback"]
    PC["ProfileController · REST"]
    RS["AccountRegistrationService · application"]
    AS["AccountAuthenticationService · application"]
    PS["CustomerProfileService · application"]
    CS["CustomerContactService · application"]
    TOK["AccountTokenPolicy"]
    OIDC["GoogleOidcAdapter"]
    CONTACT["ContactRequestKafkaAdapter"]
    PUBLISH["IdentityOutboxKafkaAdapter"]
    ADB["AccountShardRepository"]
    SRED["SessionRedisAdapter"]
    RRED["AccountRouteCacheAdapter"]
    STORE["AvatarStorageAdapter"]
  end
  GW -->|"Registration and activation · REST"| AC
  GW -->|"Login, session and forwarded OIDC callback · REST"| AU
  GW -->|"Own-profile requests · REST"| PC
  AC -->|"Register or verify one-time activation"| RS
  AU -->|"Verify credentials or reconcile OIDC callback"| AS
  PC -->|"Read or update authorised profile"| PS
  RS -->|"Generate or verify Identity-owned token"| TOK
  AS -->|"Verify Google authorization and identity"| OIDC
  OIDC -->|"Exchange code and validate ID token · HTTPS/OIDC"| GOOGLE
  AS -->|"Track lockouts and revocations"| SRED
  RS & AS & PS -->|"Find authoritative account and persist changes"| ADB
  AS & PS -->|"Look up account route, fall back to directory"| RRED
  PS -->|"Store and serve authorised avatar link"| STORE
  RS -->|"Record proposed activation delivery intent in outbox"| ADB
  K -->|"Baseline authorised contact request · Kafka; not wired by bootstrap"| CONTACT
  CONTACT -->|"Resolve minimum allowed contact data"| CS
  CS -->|"Read authoritative contact and consent"| ADB
  CONTACT -->|"Reply to the authorised requester · Kafka"| K
  PUBLISH -->|"Read and update outbox"| ADB
  PUBLISH -->|"Proposed activation delivery intent · Kafka"| K
  ADB -->|"Read directory/shards · JDBC"| DIR
  SRED -->|"Persist session state · Redis"| SESSION
  RRED -->|"Cache shard routes · Redis"| ROUTE
  STORE -->|"Private avatar traffic · S3 API"| OBJ
```

## Backend supporting: Discovery

**Key:** The outline is the Discovery container. Partner arrows denote brokered exchanges; PMS browse is not live stay inventory.

```mermaid
flowchart TB
  accTitle: Customer Portal Discovery backend components
  accDescr: The outline is the Discovery container. Partner arrows denote brokered exchanges; PMS browse is not live stay inventory.
  GW["API gateway"]
  PP["Local Provider Portal"]
  PMS["Shared PMS Listing Search (proposed)"]
  DDB[("Discovery DB")]
  R[("Discovery Redis")]
  subgraph D["Discovery service"]
    SC["ProviderSearchController · REST"]
    RC["ProviderRoomsController · REST"]
    SS["ProviderSearchService · application"]
    RS["ProviderRoomDetailsService · application"]
    PPA["ProviderCatalogueKafkaAdapter"]
    PMA["PmsCatalogueKafkaAdapter"]
    CP["SearchPageCacheAdapter"]
    SRC["ListingOriginRepository"]
  end
  GW -->|"Search and lazy loading · REST"| SC
  GW -->|"Open provider and room details · REST"| RC
  SC -->|"Validate filters and select one source"| SS
  RC -->|"Resolve market and owner for direct-link-safe lookup"| RS
  SS & RS -->|"Route local search and room details to the local owner"| PPA
  SS & RS -->|"Route partner browse and details to the published catalogue"| PMA
  PPA -->|"Send local search criteria including the requested stay · Kafka"| PP
  PP -->|"Return correlated stay-aware results and local details · Kafka"| PPA
  PMA -->|"Send partner catalogue filters without stay dates · Kafka"| PMS
  PMS -->|"Return correlated catalogue stock, base prices and original owner IDs · Kafka"| PMA
  PPA & PMA -->|"Resolve typed response or source error to waiting application call"| SS & RS
  SS -->|"Coalesce/cache results when source freshness allows"| CP
  SS & RS -->|"Record or resolve authoritative listing origin"| SRC
  CP -->|"Search page and reply cache · Redis"| R
  SRC -->|"Read/write listing-source mapping · JDBC"| DDB
```

The [browser contract](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml#L351-L374) selects one source by market, with no fallback. PMS catalogue stock and base prices do not confirm availability or discounts for a stay. Commerce obtains the current quote from the owning Provider Portal (via PMS Booking Relay for partner rooms) before payment. Every selected amenity must belong to the same qualifying room; an unavailable source is not a successful empty page.

## Backend supporting: Reviews

**Key:** The outline is the Reviews container. Local PP statistics are distinct from proposed PMS Rating Sharing.

```mermaid
flowchart TB
  accTitle: Customer Portal Reviews components
  accDescr: The outline is the Reviews container. Local PP statistics are distinct from proposed PMS Rating Sharing.
  GW["API gateway"]
  K[("Squad Kafka")]
  PP["Provider Portal"]
  PMS["Shared PMS Rating Sharing (proposed)"]
  DB[("Review shards and archive")]
  C[("Reviews Redis")]
  subgraph R["Reviews service"]
    RC["ReviewController · REST"]
    RW["CustomerReviewService · application"]
    RS["ProviderRatingStatisticsService · application"]
    EP["ReviewEligibilityProjectionService · application"]
    BA["BookingEventKafkaAdapter"]
    PA["ProviderRatingKafkaAdapter"]
    PMA["PmsRatingKafkaAdapter (proposed)"]
    RV["ReviewShardRepository"]
    RP["ReviewEligibilityRepository"]
    CA["ReviewCacheAdapter"]
  end
  GW -->|"Read/write eligible customer reviews · REST"| RC
  RC -->|"Validate review policy and ownership"| RW
  RW -->|"Check booking and first-day eligibility"| RP
  RW -->|"Persist or archive review; invalidate affected data"| RV & CA
  K -->|"Deliver Commerce booking events · Kafka"| BA
  BA -->|"Update local booking eligibility"| EP
  EP -->|"Persist eligibility projection"| RP
  PP -->|"Request provider statistics · Kafka"| PA
  PA -->|"Delegate requested provider scope"| RS
  PA -->|"Return correlated stats, or retryable failure if a required shard is unavailable · Kafka"| PP
  PMS -->|"Proposed statistics request · Kafka"| PMA
  PMA -->|"Delegate proposed rating scope"| RS
  PMA -->|"Return proposed aggregate result · Kafka"| PMS
  RS -->|"Route by providerId and aggregate only the required shards"| RV
  RS -->|"Use cache without converting source failure to zero reviews"| CA
  RV & RP -->|"Persist service-owned data · JDBC"| DB
  CA -->|"Cache scoped statistics/page · Redis"| C
```

For local PP statistics, zero reviews means a successful lookup found no reviews. If any required shard is unavailable, return a retryable batch failure. Proposed PMS Rating Sharing is separate and does not prove local PP support.

## Backend supporting: Notification Service

The Notification Service is an agreed M2 boundary. This PR supplies the bootstrap scaffold on private port 8086; the components and interfaces below describe planned implementation. There are no implemented public inbox/SSE routes or live email deliveries in #33.

**Key:** The outline is the Notification container. Stores and relay are outside it; feature interfaces are proposed or unresolved.

```mermaid
flowchart TB
  accTitle: Customer Portal Notification target components
  accDescr: The outline is the Notification container. Stores and relay are outside it; feature interfaces are proposed or unresolved.
  GW["API gateway"]
  K[("Squad Kafka")]
  DB[("Notification PostgreSQL")]
  C[("Notification Redis cache")]
  SMTP["External SMTP relay"]
  IDCONTACT["Identity-owned contact and consent<br/>lookup/projection contract unresolved"]
  subgraph N["Notification service"]
    KA["NotificationIntentKafkaAdapter · proposed inbound"]
    IC["NotificationInboxController · proposed authenticated REST"]
    SC["NotificationStreamController · proposed authenticated SSE"]
    TIMER["DeliveryRetryScheduler"]
    CONTACT["RecipientContactPort · proposed"]
    DS["NotificationDeliveryService · application"]
    IS["CustomerNotificationInboxService · application"]
    VIS["Event-suggestion visibility check · mechanism unresolved"]
    R["NotificationRepository"]
    FC["NotificationFanoutCacheAdapter"]
    MAIL["SmtpDeliveryAdapter · ChannelDeliveryPort"]
  end
  K -->|"Proposed delivery intents from Identity, Commerce or Engagement · Kafka"| KA
  KA -->|"Delegate versioned intent and stable deduplication key"| DS
  GW -->|"Proposed list of owned notifications · REST"| IC
  GW -->|"Proposed subscribe/resume for authenticated customer · SSE"| SC
  IC & SC -->|"Scope inbox reads and replay to the authenticated customer"| IS
  TIMER -->|"Claim due attempts for bounded retry"| DS
  DS -->|"Persist inbox and record deduplicated channel attempt and result"| R
  DS -->|"Resolve minimum contact/consent when email is applicable"| CONTACT
  CONTACT -->|"Proposed scoped lookup or projection; mechanism undecided"| IDCONTACT
  DS -->|"Send permitted email and read relay result"| MAIL
  DS -->|"Notify active stream subscribers only after inbox commit"| FC
  IS -->|"Read owned inbox and replay after cursor from durable records"| R
  IS -->|"Suppress ineligible event suggestions on read, replay and live delivery"| VIS
  IS -->|"Subscribe to transient fan-out"| FC
  R -->|"Persist inbox and attempts · JDBC"| DB
  FC -->|"Optional ephemeral acceleration · Redis"| C
  MAIL -->|"Submit transactional message · SMTP"| SMTP
  SMTP -->|"Report relay acceptance or failure; not recipient delivery · SMTP"| MAIL
  MAIL -->|"Return relay result for durable attempt update"| DS
```

Identity owns activation tokens, account contact and consent; Commerce owns confirmed booking and Premium state; Regional Engagement owns current favourite/schedule eligibility. Notification owns templates, channel attempts and per-recipient/channel deduplication, not those business decisions. Use durable inbox state and bounded retries. For inbox reads, replay and live delivery, suppress event suggestions if Premium is inactive or the event is no longer favourited. Commerce owns Premium and Regional Engagement owns favourite state; the visibility-check transport or projection is unresolved. On reconnect, authorize the customer and replay from PostgreSQL using `Last-Event-ID`; reload the inbox if that cursor is too old. Redis fan-out is not the source of replay truth. A read-state write endpoint is outside the pinned browser contract. Persist relay acceptance, definitive failure or an unknown acknowledgement outcome separately; SMTP acceptance is not an end-user delivery receipt. Production egress, schemas, consent/contact projection and retry policy must be reviewed before enabling adapters.

## Frontend 1: Room Discovery business component

A business-domain package. It renders search and provider pages but takes its paging behavior from the headless component below.

**Key:** The outline is a package inside the React SPA, not a separate process. The web proxy and gateway are external to the SPA.

```mermaid
flowchart TB
  accTitle: Customer Portal frontend Discovery package
  accDescr: The outline is a package inside the React SPA, not a separate process. The web proxy and gateway are external to the SPA.
  subgraph D["Room Discovery package (features/discovery)"]
    SP["SearchPage<br/>UI: form, filters, result list"]
    PR["ProviderRoomsPage<br/>UI: rooms, images, discount"]
    FB["FilterBar<br/>UI: room types, categories, amenities"]
    UH["useProviderSearch<br/>hook: reads URL params, builds query"]
    RH["useProviderRooms<br/>hook"]
    SV["discoveryService<br/>service: constructs requests and maps responses and errors"]
  end
  HP["Headless paged results<br/>usePagedResults"]
  HS["Headless selection<br/>useMultiSelect"]
  HTTP["Shared HTTP client<br/>GET, POST, PUT, PATCH, DELETE"]
  STATE["Shared state layer<br/>in-memory Zustand session"]
  WEB["Same-origin HTTPS ingress and web proxy"]
  GW["CP API gateway"]

  SP -->|"Renders filters"| FB
  SP -->|"Uses search behaviour"| UH
  PR -->|"Uses room query behaviour"| RH
  FB -->|"Uses selectable filter behaviour"| HS
  UH -->|"Reads view-relevant session state"| STATE
  UH -->|"Configures paging with a loader"| HP
  HP -->|"Invokes the loader supplied by useProviderSearch"| SV
  RH -->|"Loads room data"| SV
  SV -->|"Sends typed request through shared client"| HTTP
  HTTP -->|"Same-origin HTTPS GET /api/providers/search or /api/providers/{providerId}/rooms"| WEB
  WEB -->|"Forward API call · private HTTP"| GW
```

| Component | Layer and technology | Responsibility |
|---|---|---|
| SearchPage, ProviderRoomsPage, FilterBar | UI, React and TypeScript | Render and handle user input. Use a responsive grid (CP-SEARCH-M03). |
| useProviderSearch, useProviderRooms | Hook, React and TypeScript | Keep filters in the URL, call the service through typed functions, expose loading, empty, error and data states. |
| discoveryService | Service, TypeScript | Own endpoint paths, construct typed requests and map responses and errors. |
| Shared HTTP client | Service, Fetch API | Send requests, add the token, refresh on 401 once and map errors. |
| Shared state layer | State, Zustand | Hold the in-memory session projection outside the UI, hook and service packages. |

## Frontend 2: headless paged results

The headless component holds paging behaviour without markup. Search and Booking History render different layouts and each provides a keyboard-accessible **Load more** button. Scrolling is an optional trigger, not the only way to page.

**Key:** The outline is shared hook behaviour inside the React SPA. Unboxed callers render the UI; return arrows carry hook results.

```mermaid
flowchart TB
  accTitle: Customer Portal frontend headless paging package
  accDescr: The outline is shared hook behaviour inside the React SPA. Unboxed callers render the UI; return arrows carry hook results.
  RV["Room Discovery result list<br/>card grid"]
  BH["Booking history<br/>grouped table"]
  subgraph H["Headless paged results (shared/headless/paged-results)"]
    PH["usePagedResults<br/>public hook"]
    CUR["Cursor state<br/>next cursor, hasMore"]
    ST["View state<br/>loading, results, empty,<br/>source unavailable and retry"]
    OBS["Viewport observer<br/>IntersectionObserver loads the next page"]
    DED["Request guard<br/>cancels stale fetches, drops duplicate IDs"]
  end
  LOADER["Loader interface supplied by the caller"]

  RV -->|"Supplies search loader; wires Load more and Retry to loadMore and retry"| PH
  BH -->|"Supplies booking loader; wires Load more and Retry to loadMore and retry"| PH
  PH -->|"Returns items and status; caller renders cards"| RV
  PH -->|"Returns items and status; caller renders grouped rows"| BH
  PH -->|"Maintains the next cursor"| CUR
  PH -->|"Exposes loading, data and error state"| ST
  PH -->|"Connects optional scroll observation"| OBS
  OBS -->|"Triggers the next eligible page load"| DED
  PH -->|"Guards against stale or repeated requests"| DED
  DED -->|"Invokes the caller's typed loader"| LOADER
```

| Element | Technology | Responsibility |
|---|---|---|
| usePagedResults | React hook, TypeScript | Returns `items`, `status`, `loadMore` and `retry`. Each caller renders its own results. |
| Cursor state | TypeScript | Tracks the opaque cursor and whether more pages exist (CP-SEARCH-M02). |
| View state | React, TypeScript | Distinguishes loading, results, a completed empty result, and an unavailable required source with retry. A retry preserves the selected city, dates and filters. |
| Viewport observer | IntersectionObserver | Loads the next page when the sentinel enters view. |
| Request guard | TypeScript, AbortController | Cancels stale requests and removes duplicate IDs across result pages. |

For the M2 search design, a validated market selects one required source. A completed search with no matches displays an empty state. If that source is unavailable, the UI displays a retry state for the same search rather than presenting the response as an empty result. This does not establish cross-squad contract approval [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

### Ultimo reuse to demonstrate (FE-U01/U02)

| Shared behaviour | First use | Second use |
|---|---|---|
| Common dialog via `useDialog` | Mobile search filter drawer | Booking cancellation confirmation |
| Common multi-select via `useMultiSelect` | Search amenities | Rating feedback options |
| Business paging via `usePagedResults` | Room Discovery card grid | Booking history grouped table |
| Business submit/wait/error via `useAsyncAction` | Booking checkout | Premium purchase |
