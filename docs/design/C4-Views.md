# C4 views of the Customer Portal

The two container views show the Customer Portal applications and data stores. Each component view opens the named service or frontend package. The outlined frame marks its scope. Rounded symbols identify storage or the Kafka broker. External boxes show callers, adjacent containers and external systems. Arrows point from the caller, publisher or dependency to its destination, with the purpose and cross-process protocol labelled. The deployment table records machine placement separately.

## C4 levels in this document

| C4 level | View | Assessed |
|---|---|---|
| 1. System context | [System context](#system-context-supporting-view) | No, a supporting view |
| 2. Container | [Backend containers](#backend-container-diagram), [frontend containers](#frontend-container-diagram) | Yes, 2 of 6 |
| 3. Component | [Commerce](#backend-1-commerce-service), [Regional Engagement](#backend-2-regional-engagement-service), [Room Discovery](#frontend-1-room-discovery-business-component), [headless paged results](#frontend-2-headless-paged-results) | Yes, 4 of 6 |
| Deployment | [Five machines](#deployment-ultimo-five-machines) | No, a table |
| 4. Code | The repository folders; `architecture/CONTEXT.md` maps each container and component to its folder | No |

## System context (supporting view)

Who uses the Customer Portal and which outside systems it depends on. It is not one of the six assessed diagrams; it gives the container views a starting point.

```mermaid
flowchart TB
  CUST(["Customer<br/>Person: searches, books, pays, reviews.<br/>Premium adds events and favourites."])
  ADMIN(["Event administrator<br/>Person: manages regional events"])
  CP["Customer Portal<br/>Software system: web app, gateway<br/>and five Spring Boot services"]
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
  CP -->|"Capture, transfer, refund and reverse payments · HTTPS"| STRIPE
  PMS -->|"Relay owner requests · Kafka"| OPP
  PMS -->|"Replies and outcomes · Kafka"| CP
  OPP -->|"Owner replies and outcomes · Kafka"| PMS
  STRIPE -->|"Report payment outcomes · HTTPS signed webhook"| CP
  CUST -->|"Enter card details in hosted fields · HTTPS"| STRIPE
  CUST -->|"Sign in with Google · HTTPS browser redirect"| GOOGLE
  CP -->|"Exchange the authorization code and verify the ID token · OIDC over HTTPS"| GOOGLE
  CP -->|"Send transactional email · SMTP"| MAIL
  MAIL -->|"Deliver mail"| CUST
  CUST -->|"Load room photos and logos · HTTPS GET"| IMG
```

| External system | Owner | What CP exchanges with it | CP containers involved | Agreed in |
|---|---|---|---|---|
| Provider Portal | Partner team | Search pages, quotes, reservation requests and outcomes, release and refund decisions, event suggestions, review eligibility and statistics | Discovery, Commerce, Regional Engagement, Reviews | [api-contract](https://github.com/ISYS3462-Group10HN/api-contract), [CP–PP decisions](CP-PP-Integration-Decisions.md) |
| Shared PMS | Both squads | Proposed partner catalogue search, quote, create, cancellation, replies and booking outcomes; review statistics | Discovery, Commerce, Reviews | Two-squad PMS contract, open in [#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31) |
| Stripe, test mode | Stripe | Hosted card entry, Premium and booking captures, hotel transfers, refunds and transfer reversals, signed webhooks | SPA, ingress, gateway, Commerce | Customer Portal OpenAPI, `/webhooks/payments/stripe`; [payment flow](Payment-and-Refund-Flows.md) |
| Google Identity | Google | OAuth 2.0 authorization code and OIDC ID token for SSO sign-in and sign-up | SPA, ingress, gateway, Identity | Customer Portal OpenAPI, `/auth/sso/{provider}` |
| Email service | SMTP relay chosen at deployment | Activation, booking confirmation, notification and Premium expiry mail | Identity, Commerce, Regional Engagement | [Requirements coverage](Requirements-Coverage.md) |
| Partner image hosts | PP and PMS | Room photos and provider logos at the URLs in search results | SPA | Customer Portal OpenAPI, `logoUrl` |

## Backend container diagram

The boundary covers the CP backend and its supporting infrastructure. Provider Portal, PMS, Stripe, Google and the mail service are external systems. The shared Kafka connection shows the proposed Ultimo path with a contract-compatible mock for gaps in the real Provider service. Each Spring Boot service registers and sends heartbeats to Eureka over HTTP with credentials.

```mermaid
flowchart TB
  WEB["CP frontend<br/>Nginx ingress and web containers, Machine 3"]
  subgraph CP["Customer Portal backend"]
    GW["API gateway<br/>Spring Cloud Gateway<br/>JWE check, rate limit, login circuit breaker,<br/>health-checked load balancing"]
    SD["Service registry<br/>Eureka, credentials required"]
    ID["Identity and Profile service<br/>Spring Boot, 2 instances"]
    DS["Discovery service<br/>Spring Boot"]
    CO["Commerce service<br/>Spring Boot"]
    EN["Regional Engagement service<br/>Spring Boot"]
    RV["Reviews service<br/>Spring Boot, 2 instances"]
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
    RVD[("Review shards 1 and 2 + archive<br/>PostgreSQL")]
    OBJ[("Avatar storage<br/>MinIO")]
  end
  PP["Local Provider Portal"]
  PMS["Shared PMS, Machine 5<br/>Listing Search, Booking Relay<br/>and proposed Rating Sharing"]
  OK[("Owning squad Kafka broker<br/>Machine 4")]
  OPP["Owning Provider Portal<br/>other squad"]
  STRIPE["Stripe test mode"]
  GOOGLE["Google identity"]
  MAIL["Email service"]

  WEB -->|"Forward /api requests and streams · REST, SSE over private HTTP"| GW
  STRIPE -->|"Signed payment webhook · HTTPS to the Machine 3 ingress, forwarded on /api"| WEB
  GW -->|"Find healthy instances · Eureka HTTP"| SD
  GW -->|"Route requests · REST"| ID & DS & CO & RV
  GW -->|"Route requests and streams · REST/SSE"| EN
  GW -->|"Check token revocation, read-only ACL · Redis"| SEC
  ID & DS & CO & EN & RV -->|"Publish and consume · Kafka"| K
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
  EN -->|"Store favourites and notifications · JDBC"| END
  RV -->|"Store, archive and aggregate reviews · JDBC"| RVD
  PP -->|"Exchange portal requests and outcomes · Kafka"| K
  K -->|"Discovery catalogue, Commerce booking requests and proposed rating snapshots · Kafka"| PMS
  PMS -->|"Catalogue and booking replies and outcomes · Kafka"| K
  PMS -->|"Relay owner requests and proposed rating snapshots · Kafka"| OK
  OK -->|"Deliver requests and proposed rating snapshots · Kafka"| OPP
  OPP -->|"Owner replies and outcomes · Kafka"| OK
  OK -->|"Deliver owner replies and outcomes · Kafka"| PMS
  CO -->|"Handle sandbox payments · HTTPS"| STRIPE
  ID -->|"Verify Google identity · OpenID Connect over HTTPS"| GOOGLE
  ID & CO & EN -->|"Send account and workflow mail · SMTP"| MAIL
```

| Container | Responsibility | Technology | Talks over |
|---|---|---|---|
| API gateway | Single entry point. Checks the JWE and revocation, applies rate limits, and routes `lb://` requests to instances discovered in Eureka. The load balancer refreshes instances every 5 s and skips any whose readiness check fails (BE-U07). Opens the breaker when no Identity instance is healthy | Spring Cloud Gateway, Spring Cloud LoadBalancer, Resilience4j | REST, SSE |
| Service registry | Maintains the list of healthy instances. Services authenticate to register and send heartbeats. The gateway authenticates to look up routes. | Eureka | HTTP |
| Identity and Profile | Registration, activation, login, SSO, sessions, lockout, profile, shard routing and moves, avatars | Spring Boot | REST in, Kafka out |
| Discovery | Requests search pages from PP and published partner listings from PMS. Combines identical in-flight requests and caches pages where upstream freshness and invalidation are available. Records which squad and portal own each PMS listing so a booking reaches the right owner | Spring Boot | REST in, Kafka to PP and PMS |
| Commerce | Premium purchase and expiry, checkout, payment outcomes, cancellations and booking history | Spring Boot | REST in, Kafka to local PP, proposed PMS Booking Relay and internal services; HTTPS to Stripe |
| Regional Engagement | Events, favorites, suggestion jobs, notifications and the live stream | Spring Boot | REST and SSE in, Kafka to PP and internal |
| Reviews | Reviews, archive, feedback options, statistics for PP and the PMS | Spring Boot | REST in, Kafka to PP and PMS |
| Kafka broker | Carries every service-to-service and partner message. Each service authenticates with its own principal and topic ACLs. Services authenticate with SASL/SCRAM-SHA-512 over TLS and verify the broker hostname against the squad CA. TLS encrypts messages between machines. The bootstrap admin uses SASL/PLAIN over TLS to create topics, ACLs and SCRAM users. | Apache Kafka | Kafka |
| Redis instances | One per service, each password-protected on a private network (BE-U03). The session instance is dedicated to JWE revocation and lockout counters (CP-LOGIN-M04). Identity owns it. The gateway reads it through a read-only ACL user so that every request can be rejected without an extra Identity call. If the session instance is unreachable, the gateway fails closed: it returns a controlled 503 and never accepts a token it cannot check (CP-LOGIN-U06). | Redis | Redis protocol |

### Redis cache entries (BE-M08)

| Owner | Cached data | Access path | Expiry or invalidation |
|---|---|---|---|
| Identity session | Revoked JWE ID; failed-login counter per account | Gateway on every authenticated request; Identity at login | Revocation entry until the token's `exp`. Counter window 60 s, lock 15 min. |
| Identity routes | Keyed hash of email → shard ID | Email login and profile reads | Deleted when the account migrates. A miss falls back to the indexed directory. |
| Discovery search | Result page keyed by the upstream source and normalized country, market code, dates, quantity, categories, room types, amenities, keyword and cursor | Searches and lazy-loaded pages (CP-SEARCH-M02) | Up to 60 s, capped by upstream expiry and subject to upstream invalidation. Until those signals are available, combine identical in-flight requests. Checkout requests current pricing from PP. |
| Discovery, Commerce replies | Correlated Kafka replies by request ID | Adapter waiting on a reply; retries with the same ID | 120 s TTL |
| Engagement | Premium event list and detail pages | Premium customers browsing events | 5 min TTL, evicted on any admin edit to the event |
| Reviews | Statistics per provider and request scope; first page of each provider's active reviews | PP statistic requests; customers opening a provider | Evicted on create, edit or archive of a review for that provider |

### Internal Kafka topics

| Topic | Producer | Consumers | Why |
|---|---|---|---|
| `cp.commerce.booking-events` | Commerce | Reviews, Engagement | Reviews learns which stays can be reviewed and from when. Engagement creates booking notifications |
| `cp.commerce.membership-events` | Commerce | Engagement, Identity | Premium started or expired, for event access and the profile view |
| `cp.identity.contact.request` / `.reply` | Engagement | Identity | Email address for a notification, only when needed |

## Frontend container diagram

The frontend has three containers. On Machine 3, the HTTPS ingress terminates TLS and balances two static web containers. Each serves the bundle and forwards `/api` to the gateway. The SPA executes in the user's browser and reaches everything through one origin, so it needs no CORS exemptions.

```mermaid
flowchart TB
  U(["Person: customer or event administrator"])
  subgraph FE["Customer Portal frontend"]
    ING["HTTPS ingress<br/>nginx, TLS 1.2/1.3,<br/>sets HSTS, CSP and other security headers"]
    NG["Static web server, 2 containers<br/>nginx, unprivileged,<br/>serves the bundle and proxies /api"]
    SPA["Browser application<br/>React, TypeScript, Vite<br/>feature packages: identity, discovery, booking,<br/>membership, events, reviews, notifications"]
  end
  GW["CP API gateway"]
  GOOGLE["Google Identity<br/>sign-in page"]
  STRIPE["Stripe Checkout and Elements"]
  CDN["Provider image hosting<br/>room images and logos"]

  U -->|"Uses the application in a browser"| SPA
  SPA -->|"Load the app and call /api · HTTPS REST with JWE bearer, same origin"| ING
  SPA -->|"Read live updates · fetch-based SSE over HTTPS with JWE bearer"| ING
  ING -->|"Forward requests, retry the other container on failure · HTTP"| NG
  NG -->|"Forward /api requests and streams · REST, SSE over private HTTP"| GW
  SPA -->|"Follow the authorization URL from the gateway · HTTPS browser redirect"| GOOGLE
  GOOGLE -->|"Return the authorization code to the SSO callback · HTTPS browser redirect"| ING
  SPA -->|"Enter payment details in hosted fields · HTTPS"| STRIPE
  STRIPE -->|"Send signed payment webhook · HTTPS"| ING
  SPA -->|"Load room photos and logos · HTTPS GET"| CDN
```

| Container | Responsibility | Technology |
|---|---|---|
| HTTPS ingress | Terminates TLS, adds HSTS, CSP, `nosniff` and referrer-policy headers, and balances the web containers | nginx |
| Static web server | Serves the bundle, falls back to `index.html` for client routes, forwards `/api` to the gateway and retries an eligible request once when the gateway is unreachable | nginx (unprivileged) |
| Single-page app | All screens. Each feature package keeps UI, hooks and services in separate files. The session (access token, customer, role) lives in a Zustand store in memory, never in localStorage; the refresh token is an HttpOnly cookie the app cannot read. Server data is cached by TanStack Query | React, TypeScript, Vite, Zustand, TanStack Query |

Avatars stay in a private bucket. The profile response's `avatarUrl` is a short-lived signed link to the customer's own image, so it cannot be guessed or reused later. Card details go straight from the browser to Stripe's iframe, so they never touch CP. The CSP allows only Stripe's script, frame and API origins beyond the portal's own.

## Deployment (Ultimo, five machines)

| Machine | Runs |
|---|---|
| 1. Backend A | Identity instance 1, Discovery, Commerce, Reviews instance 1, account shard A, review shard 1, Commerce DB, Discovery DB, session Redis, Discovery, Commerce and Reviews Redis |
| 2. Backend B | Identity instance 2, Regional Engagement, Reviews instance 2, account directory, account shard B, review shard 2, Engagement DB, Identity route Redis, Engagement Redis, MinIO |
| 3. Frontend | HTTPS ingress and two static web containers. The SPA executes in the browser. |
| 4. Infrastructure, shared with PP | Kafka, API gateway, Eureka service registry (`infra/service-registry`), and a PP test fixture when used for local validation |
| 5. PMS, shared across squads | PMS service and its database |
| Outside the five machines | The customer's browser running the SPA, Stripe test mode, Google Identity, the SMTP relay and partner image hosts, reached over the public internet. Stripe webhooks and the Google callback arrive through the Machine 3 HTTPS ingress. |

Every service, database and cache runs in Docker, one Compose stack per machine. The two Identity and Reviews instances sit on different machines, to tolerate instance failures when the relevant databases, directory and cache are reachable. Machine 4 is a single point of failure for Kafka and the gateway. The reactive gateway scales first by a second replica on Machine 4 behind the web proxy, without moving it off the machine DEP-U04 assigns.



Inside two backend services and two frontend components. Containers outside the one being shown appear as plain boxes.

The direct arrows to Provider Portal in the component views are logical publisher-to-consumer relationships. Their transport remains Kafka; they do not introduce a direct HTTP connection. Broker placement is shown in the backend container and deployment views.

## Backend 1: Commerce service

Handles Premium purchase, checkout, cancellation and booking history. External system: Stripe sandbox (Connect). Partner: Provider Portal; the proposed cross-squad path uses shared PMS Booking Relay. For a local booking, Commerce captures the customer's payment before requesting the reservation. Local PP holds inventory while awaiting receptionist approval and authorises the release or refund. Commerce executes the authorised action, including any eligible Stripe transfer or reversal, and reports the customer refund and provider recovery outcomes separately. For a cross-squad PMS booking, the requesting CP collects and, when authorised by a definitive outcome, refunds its own original charge. `OUTCOME_UNKNOWN` remains pending and does not trigger a refund. Cross-squad settlement is a separate proposed process; the local escrow transfer and reversal flow is not applied to it. The shared PMS contract remains subject to agreement under #31.

```mermaid
flowchart TB
  GW["API gateway"]
  subgraph C["Commerce service"]
    BC["Booking controller<br/>REST"]
    MC["Membership controller<br/>REST"]
    WH["Stripe webhook controller<br/>REST, signature check"]
    CK["Checkout use case<br/>validate quantity and price, persist order"]
    CN["Cancellation use case"]
    MS["Membership use case<br/>activate, expire"]
    PAY["Payment workflow<br/>authorise, capture, release, refund, reverse transfer"]
    OH["Outcome handler<br/>revision check, dedup"]
    PA["Stripe adapter<br/>PaymentPort"]
    PMA["PMS booking adapter<br/>Kafka request/reply"]
    PPA["Provider Portal adapter<br/>ProviderPortalPort, Kafka request/reply"]
    REPO["Repositories<br/>orders, payments, memberships,<br/>idempotency, outbox, inbox"]
    OB["Outbox relay"]
    EXP["Expiry scheduler<br/>daily"]
  end
  DB[("Commerce DB")]
  K[("Kafka")]
  STRIPE["Stripe test mode"]
  PP["Provider Portal"]
  PMS["Shared PMS<br/>Booking Relay"]
  EN["Regional Engagement service"]

 GW -->|"REST"| BC & MC
  GW -->|"Forward signed webhook · REST"| WH
  BC -->|"Validate checkout"| CK
  BC -->|"Request cancellation"| CN
  MC -->|"Start membership purchase"| MS
  WH -->|"Reconcile booking payment"| PAY
  WH -->|"Reconcile membership payment"| MS
  CK -->|"Get current price and validate quote"| PPA
  CK -->|"Persist order ID and quote"| REPO
  CK -->|"Start payment"| PAY
  PAY -->|"Persist attempt and record outcome"| REPO
  PAY -->|"Initiate or reconcile charge"| PA
  PAY -->|"After capture, request reservation"| PPA
  CN -->|"Send cancellation request"| PPA
  MS -->|"Initiate Premium purchase"| PA
  MS -->|"Record membership and outbox event"| REPO
  EXP -->|"Expire membership when due"| MS
  OH -->|"Local: apply PP-authorised release or refund"| PAY
  OH -->|"PMS: refund own charge only after definitive authorisation"| PAY
  OH -->|"Persist outcomes and separate settlement status"| REPO
  PPA -->|"Record request and reconciliation state"| REPO

  PPA -->|"Local quote, booking and cancellation requests · Kafka"| PP
  PP -->|"Correlated replies · Kafka"| PPA
  PP -->|"Booking outcomes and decisions · Kafka"| OH

  CK -->|"Get partner quote"| PMA
  PAY -->|"After capture, request partner reservation"| PMA
  CN -->|"Request partner cancellation"| PMA
  PMA -->|"Record request and reconciliation state"| REPO

  PMA -->|"Partner quote, create and cancellation · Kafka"| PMS
  PMS -->|"Correlated partner replies · Kafka"| PMA
  PMS -->|"Partner outcomes; unknown stays pending · Kafka"| OH

  REPO -->|"Read and write records · JDBC"| DB
  OB -->|"Read pending outbox and mark publication · JDBC"| DB
  OB -->|"Publish internal events · Kafka"| K
  K -->|"Deliver booking and membership events · Kafka"| EN
  PA -->|"Call sandbox gateway · HTTPS"| STRIPE
```

| Component | Responsibility | Technology | Channel |
|---|---|---|---|
| Booking and membership controllers | Validate input, take the customer from the token, enforce the Idempotency-Key | Spring Web | REST |
| Webhook controller | Verify the Stripe signature on the raw body and drop repeated event IDs | Spring Web | REST (webhook forwarded by the ingress) |
| Checkout use case | Validate rooms ≤ adults + children and persist the order with the authoritative quote | Java | In-process |
| Payment workflow | Persist each attempt before calling Stripe and request the reservation only after verified capture. For local bookings, execute PP-authorised releases and refunds and any eligible transfer reversal. For PMS bookings, collect and, when authorised by a definitive outcome, refund the requesting CP's original charge; cross-squad settlement is separate. | Java | In-process |
| Outcome handler | Deduplicate and persist local PP and PMS booking outcomes. Apply local PP decisions in revision order. Keep a PMS `OUTCOME_UNKNOWN` pending without refund; pass a refund action to the payment workflow only after a definitive failure or confirmed cancellation authorises it. | Spring Kafka listener | Kafka |
| Provider Portal adapter | Builds requests, waits for the correlated reply, resends on timeout | Spring Kafka | Kafka request/reply |
| Stripe adapter | Calls Stripe with stable idempotency keys | Stripe Java SDK | HTTPS |
| Outbox relay | Publishes rows written in the same transaction as the state change | Spring Kafka | Kafka |
| Expiry scheduler | Ends Premium at `validUntil`, sends the expiry email, publishes the change | Spring Scheduling | In-process, Kafka |
| PMS booking adapter | Sends partner quote, create and cancellation requests through Booking Relay and correlates replies | Spring Kafka | Kafka request/reply |

The PMS path is proposed design evidence. Discovery reads the shared catalogue; Commerce reaches the owning Provider Portal through Booking Relay. Each portal uses its own squad broker. The [Squad 10 adapter mapping at `a24c3b0`](https://github.com/ISYS3462-Squad10HN/api-contract/blob/a24c3b0b8250b008e6a5f0cb877bef9212dca1dc/API%20contracts/pms/squad10-proposal.md#cross-squad-adapter-baseline-team-19-m1-design) distinguishes permitted resends from reconciliation after `OUTCOME_UNKNOWN`. The shared contract and deployed connectivity remain open under #31.

## Backend 2: Regional Engagement service

Handles events, favourites, suggestion delivery and notifications. External system: email. Partner: Provider Portal. CP provisions both topics and queues a request on an eligible favourite. The bonus scheduler can defer it to the published two-month cutoff. PP returns up to two ranked available providers. Verify the timing fixture end to end under #1.

```mermaid
flowchart TB
  GW["API gateway"]
  subgraph E["Regional Engagement service"]
    EC["Event controller<br/>REST, admin role"]
    FC["Favourite controller<br/>REST, Premium only"]
    NC["Notification controller<br/>REST and SSE"]
    EP["Entitlement policy<br/>Premium and admin checks"]
    SCH["Optional bonus scheduler<br/>two-month notification timing"]
    JOB["Due-job runner<br/>every minute"]
    OUT["Suggestion outbox relay"]
    SC["Suggestion consumer<br/>dedicated consumer group"]
    RC["Recipient check<br/>active Premium, active favourite, current schedule"]
    NS["Notification service<br/>inbox, SSE fan-out, email"]
    ENT["Entitlement projection<br/>from membership events"]
    REPO["Repositories<br/>events, favorites, jobs,<br/>notifications, outbox, inbox"]
  end
  DB[("Engagement DB")]
  K[("Kafka")]
  PP["Provider Portal"]
  MAIL["Email service"]
  CO["Commerce service"]

  GW -->|"REST"| EC & FC
  GW -->|"REST, SSE"| NC
  EC -->|"Check administrator or reader entitlement"| EP
  FC -->|"Check active Premium membership"| EP
  EP -->|"Read membership snapshot"| ENT
  EC -->|"Persist event changes"| REPO
  FC -->|"Save favourite and queue request when due"| REPO
  FC -->|"Calculate bonus due date when enabled"| SCH
  EC -->|"Recalculate due date on material edits"| SCH
  SCH -->|"Store or supersede scheduled job"| REPO
  JOB -->|"Claim due jobs and write request to outbox"| REPO
  OUT -->|"Read pending suggestion request"| REPO

  OUT -->|"Event-suggestion request · Kafka"| PP
  PP -->|"Correlated event-suggestion reply · Kafka"| SC

  SC -->|"Correlate reply and recheck recipient"| RC
  RC -->|"Check current entitlement"| ENT
  RC -->|"Read current favourite and schedule"| REPO
  RC -->|"Pass valid suggestion for notification"| NS
  NS -->|"Store inbox item and deduplication key"| REPO
  NC -->|"Read inbox and subscribe to live updates"| NS
  NS -->|"Send configured email · SMTP"| MAIL
  REPO -->|"Persist events, favourites and inbox · JDBC"| DB
  CO -->|"Publish membership and booking events · Kafka"| K
  K -->|"Deliver membership changes · Kafka"| ENT
```

| Component | Responsibility | Technology | Channel |
|---|---|---|---|
| Event, favorite and notification controllers | Admin CRUD, Premium-only favorites, inbox and live stream | Spring Web | REST, SSE |
| Entitlement policy and projection | Answers "is this customer Premium right now" from a local copy of membership events | Java, Spring Kafka | Kafka |
| Bonus scheduler | Works out the cutoff in the event's time zone and stores the job | Java `java.time` | In-process |
| Due-job runner | Claims due jobs and writes a durable request. Retries use the same idempotency key. | Spring Scheduling, PostgreSQL, Spring Kafka | JDBC, Kafka |
| Suggestion consumer | Receives PP's top providers on the topic CP created (CP-EVENT-U02) | Spring Kafka | Kafka |
| Recipient check | Verifies the current correlated job, schedule version, favourite and entitlement before delivery | Java | In-process |
| Notification service | Saves the notification, pushes it to open SSE streams, emails when configured | Spring Web, Jakarta Mail | SSE, SMTP |
| Suggestion outbox relay | Publishes due suggestion requests from the durable outbox to Provider Portal | Spring Kafka | Kafka |

## Frontend 1: Room Discovery business component

A business-domain package. It renders search and provider pages but takes its paging behavior from the headless component below.

```mermaid
flowchart TB
  subgraph D["Room Discovery package (features/discovery)"]
    SP["SearchPage<br/>UI: form, filters, result list"]
    PR["ProviderRoomsPage<br/>UI: rooms, images, discount"]
    FB["FilterBar<br/>UI: room types, categories, amenities"]
    UH["useProviderSearch<br/>hook: reads URL params, builds query"]
    RH["useProviderRooms<br/>hook"]
    SV["discoveryService<br/>service: maps DTOs and errors"]
  end
  HP["Headless paged results<br/>usePagedResults"]
  HS["Headless selection<br/>useMultiSelect"]
  HTTP["Shared HTTP client<br/>GET, POST, PUT, PATCH, DELETE"]
  STATE["Shared state layer<br/>in-memory Zustand session"]
  GW["CP API gateway"]

  SP -->|"Renders filters"| FB
  SP -->|"Uses search behaviour"| UH
  PR -->|"Uses room query behaviour"| RH
  FB -->|"Uses selectable filter behaviour"| HS
  UH -->|"Reads view-relevant session state"| STATE
  UH -->|"Configures paging with a loader"| HP
  UH -->|"Supplies the loader callback"| SV
  RH -->|"Loads room data"| SV
  SV -->|"Sends typed request through shared client"| HTTP
  HTTP -->|"HTTPS GET /providers/search, /providers/{providerId}/rooms"| GW
```

| Component | Layer and technology | Responsibility |
|---|---|---|
| SearchPage, ProviderRoomsPage, FilterBar | UI, React and TypeScript | Render and handle user input. Use a responsive grid (CP-SEARCH-M03). |
| useProviderSearch, useProviderRooms | Hook, React and TypeScript | Keep filters in the URL, call the service through typed functions, expose loading, empty, error and data states. |
| discoveryService | Service, TypeScript | Own endpoint paths and map response DTOs. |
| Shared HTTP client | Service, Fetch API | Send requests, add the token, refresh on 401 once and map errors. |
| Shared state layer | State, Zustand | Hold the in-memory session projection outside the UI, hook and service packages. |

## Frontend 2: headless paged results

The headless component that Room Discovery uses. It holds paging behavior with no markup, so the booking history reuses it with a different look.

```mermaid
flowchart TB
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

  RV -->|"Invokes the hook with a search loader"| PH
  BH -->|"Invokes the hook with a booking loader"| PH
  PH -->|"Maintains the next cursor"| CUR
  PH -->|"Exposes loading, data and error state"| ST
  PH -->|"Connects optional scroll observation"| OBS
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

For the proposed M1 search flow, a validated city selects one required source. A completed search with no matches displays an empty state. If that source is unavailable,the UI displays a retry state for the same search rather than presenting the response as an empty result. This does not establish cross-squad contract approval[#31](https://github.com/ISYS3462-Squad10HN/customer/issues/31).

### Ultimo reuse to demonstrate (FE-U01/U02)

| Shared behaviour | First use | Second use |
|---|---|---|
| Common dialog via `useDialog` | Mobile search filter drawer | Booking cancellation confirmation |
| Common multi-select via `useMultiSelect` | Search amenities | Rating feedback options |
| Business paging via `usePagedResults` | Room Discovery card grid | Booking history grouped table |
| Business submit/wait/error via `useAsyncAction` | Booking checkout | Premium purchase |

