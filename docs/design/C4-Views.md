# Six assessed C4 views

Proposed Customer Portal baseline. The two container views show applications and data stores. Each component view opens the named service or frontend component package. The outlined frame marks its scope. Rounded data-store symbols identify storage or the Kafka broker. Boxes outside the frame show callers, adjacent components or containers, and external systems. Arrows point from the caller, publisher or dependency to its destination. Each connection labels its purpose and the protocol where it crosses processes. The deployment table records machine placement separately.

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
    K[("Kafka broker<br/>KRaft, SASL per-service principals and ACLs")]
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
  PP["Provider Portal"]
  PMS["Shared PMS"]
  STRIPE["Stripe test mode"]
  GOOGLE["Google identity"]
  MAIL["Email service"]

  WEB -->|"Forward /api requests and streams · REST, SSE over private HTTP"| GW
  STRIPE -->|"HTTPS signed webhook"| GW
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
  PMS -->|"Cross-squad listing exchange · Kafka"| K
  CO -->|"Handle sandbox payments · HTTPS"| STRIPE
  ID -->|"Verify Google identity · OpenID Connect over HTTPS"| GOOGLE
  ID & CO & EN -->|"Send account and workflow mail · SMTP"| MAIL
```

| Container | Responsibility | Technology | Talks over |
|---|---|---|---|
| API gateway | Single entry point. Checks the JWE and revocation, applies rate limits, and routes `lb://` requests to instances discovered in Eureka. The load balancer refreshes instances every 5 s and skips any whose readiness check fails (BE-U07). Opens the breaker when no Identity instance is healthy | Spring Cloud Gateway, Spring Cloud LoadBalancer, Resilience4j | REST, SSE |
| Service registry | Maintains the list of healthy instances. Services authenticate to register and send heartbeats. The gateway authenticates to look up routes. | Eureka | HTTP |
| Identity and Profile | Registration, activation, login, SSO, sessions, lockout, profile, shard routing and moves, avatars | Spring Boot | REST in, Kafka out |
| Discovery | Requests search pages from PP and published partner listings from PMS. Serves repeated searches from a 60 s cache and merges identical concurrent misses into one Kafka request. Records which squad and portal own each PMS listing so a booking reaches the right owner | Spring Boot | REST in, Kafka to PP and PMS |
| Commerce | Premium purchase and expiry, checkout, payment outcomes, cancellations and booking history | Spring Boot | REST in, Kafka to PP and internal, HTTPS to Stripe |
| Regional Engagement | Events, favorites, suggestion jobs, notifications and the live stream | Spring Boot | REST and SSE in, Kafka to PP and internal |
| Reviews | Reviews, archive, feedback options, statistics for PP and the PMS | Spring Boot | REST in, Kafka to PP and PMS |
| Kafka broker | Carries every service-to-service and partner message. Each service authenticates with its own principal and topic ACLs. Clients authenticate with SASL/PLAIN over the private network between machines. Adding TLS to the broker listener is the hardening step for any untrusted network (see the security limitations in the design report). | Apache Kafka | Kafka |
| Redis instances | One per service, each password-protected on a private network (BE-U03). The session instance is dedicated to JWE revocation and lockout counters (CP-LOGIN-M04). Identity owns it. The gateway reads it through a read-only ACL user so that every request can be rejected without an extra Identity call. | Redis | Redis protocol |

### Redis cache entries (BE-M08)

| Owner | Cached data | Access path | Expiry or invalidation |
|---|---|---|---|
| Identity session | Revoked JWE ID; failed-login counter per account | Gateway on every authenticated request; Identity at login | Revocation entry until the token's `exp`. Counter window 60 s, lock 15 min. |
| Identity routes | Keyed hash of email → shard ID | Email login and profile reads | Deleted when the account migrates. A miss falls back to the indexed directory. |
| Discovery search | Result page keyed by a hash of normalized city, stay dates, room types, amenities, keyword and cursor | Every search and lazy-loaded page (CP-SEARCH-M02) | 60 s TTL, below PP's 120 s freshness cap. One in-flight lock per key, so concurrent misses wait for one PP request. Stale prices are safe because checkout re-quotes with PP. |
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
  GOOGLE["Google sign-in page"]
  STRIPE["Stripe Checkout and Elements"]
  CDN["Provider image hosting<br/>room images and logos"]

  U -->|"Uses the application in a browser"| SPA
  SPA -->|"Load the app and call /api · HTTPS REST with JWE bearer, same origin"| ING
  SPA -->|"Read live updates · fetch-based SSE over HTTPS with JWE bearer"| ING
  ING -->|"Forward requests, retry the other container on failure · HTTP"| NG
  NG -->|"Forward /api requests and streams · REST, SSE over private HTTP"| GW
  SPA -->|"Start Google sign-in · HTTPS browser redirect"| GOOGLE
  SPA -->|"Enter payment details in hosted fields · HTTPS"| STRIPE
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

Every service, database and cache runs in Docker, one Compose stack per machine. The two Identity and Reviews instances sit on different machines, to tolerate instance failures when the relevant databases, directory and cache are reachable. Machine 4 is a single point of failure for Kafka and the gateway. The reactive gateway scales first by a second replica on Machine 4 behind the web proxy, without moving it off the machine DEP-U04 assigns.



Inside two backend services and two frontend components. Containers outside the one being shown appear as plain boxes.

## Backend 1: Commerce service

Handles Premium purchase, checkout, cancellation and booking history. External system: Stripe sandbox. Partner: Provider Portal. Standard checkout uses a direct customer-to-provider sandbox payment and submits the booking after verified payment success. PP holds inventory while awaiting receptionist approval, independent of quote validity. CP displays the outcome of any separate return payout initiated by PP. For bonus escrow, PP authorises release and refund and owns provider recovery after transfer. Commerce executes the Stripe refund and any transfer reversal on the original platform account and reports the two outcomes separately. CP displays the customer refund status. PP follows up on unresolved or failed recovery. Any bank payout is a separate step. Final partner payloads are tracked in #1.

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
    PAY["Standard checkout payment<br/>persist attempt, check sandbox outcome"]
    ES["Bonus escrow workflow<br/>authorise, capture, release, refund, reverse transfer"]
    OH["Outcome handler<br/>revision check, dedup"]
    PA["Stripe adapter<br/>PaymentPort"]
    PPA["Provider Portal adapter<br/>ProviderPortalPort, Kafka request/reply"]
    REPO["Repositories<br/>orders, payments, memberships,<br/>idempotency, outbox, inbox"]
    OB["Outbox relay"]
    EXP["Expiry scheduler<br/>daily"]
  end
  DB[("Commerce DB")]
  K[("Kafka")]
  STRIPE["Stripe test mode"]
  PP["Provider Portal"]
  EN["Regional Engagement service"]

  GW -->|"REST"| BC & MC
  GW -->|"HTTPS webhook"| WH
  BC -->|"Validate checkout"| CK
  BC -->|"Request cancellation"| CN
  MC -->|"Start membership purchase"| MS
  WH -->|"Reconcile booking payment"| PAY
  WH -->|"Reconcile membership payment"| MS
  WH -->|"Reconcile escrow event when enabled"| ES
  CK -->|"Get current price and validate quote"| PPA
  CK -->|"Persist order ID and quote"| REPO
  CK -->|"Start standard payment when escrow is off"| PAY
  CK -->|"Start bonus path when enabled"| ES
  PAY -->|"Persist attempt before charge and record outcome"| REPO
  PAY -->|"Initiate or reconcile sandbox charge"| PA
  PAY -->|"After success, request reservation"| PPA
  CN -->|"Send customer cancellation request"| PPA
  ES -->|"Perform supported escrow operations"| PA
  ES -->|"Record escrow steps"| REPO
  ES -->|"After capture, request reservation"| PPA
  MS -->|"Initiate Premium purchase"| PA
  MS -->|"Record membership and outbox event"| REPO
  EXP -->|"Expire membership when due"| MS
  OH -->|"Apply bonus release or refund if enabled"| ES
  OH -->|"Persist PP outcome and standard return status"| REPO
  PPA -->|"Record request and reconciliation state"| REPO
  PPA -->|"Send booking requests and reconcile by order ID · Kafka"| K
  REPO -->|"Read and write Commerce records · JDBC"| DB
  OB -->|"Read pending outbox and mark publication · JDBC"| DB
  OB -->|"Publish booking and membership events · Kafka"| K
  K -->|"Deliver booking-outcome · Kafka"| OH
  PA -->|"Call sandbox gateway · HTTPS"| STRIPE
  K -->|"Deliver booking requests · Kafka"| PP
  PP -->|"Publish booking replies and outcomes · Kafka target"| K
  K -->|"Deliver booking and membership events · Kafka"| EN
```

| Component | Responsibility | Technology | Channel |
|---|---|---|---|
| Booking and membership controllers | Validate input, take the customer from the token, enforce the Idempotency-Key | Spring Web | REST |
| Webhook controller | Verify the Stripe signature on the raw body and drop repeated event IDs | Spring Web | HTTPS webhook |
| Checkout use case | Validate rooms ≤ adults + children and persist the order with the authoritative quote | Java | In-process |
| Standard checkout payment | Persist an attempt before charging. Request the reservation after verified sandbox success. | Java | In-process |
| Bonus escrow workflow | Execute PP-authorised release and refund. Reconcile any in-flight transfer, reverse the eligible amount on the original transfer, and report the refund and recovery outcomes separately. | Java | In-process |
| Outcome handler | Apply PP decisions in revision order. Project the actual return outcome for the standard path or invoke escrow policy. | Spring Kafka listener | Kafka |
| Provider Portal adapter | Builds requests, waits for the correlated reply, resends on timeout | Spring Kafka | Kafka request/reply |
| Stripe adapter | Calls Stripe with stable idempotency keys | Stripe Java SDK | HTTPS |
| Outbox relay | Publishes rows written in the same transaction as the state change | Spring Kafka | Kafka |
| Expiry scheduler | Ends Premium at `validUntil`, sends the expiry email, publishes the change | Spring Scheduling | In-process, Kafka |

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
  FC -->|"Save favourite. Queue now if bonus timing is off."| REPO
  FC -->|"Calculate a bonus due date when enabled"| SCH
  EC -->|"Recalculate bonus due date on material edits"| SCH
  SCH -->|"Store or supersede the scheduled job"| REPO
  JOB -->|"Load eligible jobs and enqueue request"| REPO
  JOB -->|"Publish event-suggestion.request via outbox · Kafka"| K
  K -->|"Deliver event-suggestion.reply · Kafka"| SC
  SC -->|"Correlate reply and recheck recipient"| RC
  RC -->|"Check current entitlement"| ENT
  RC -->|"Read current favourite and schedule"| REPO
  RC -->|"Pass valid suggestion for notification"| NS
  NS -->|"Store inbox item and deduplication key"| REPO
  NC -->|"Read inbox and subscribe to live updates"| NS
  NS -->|"Send configured email · SMTP"| MAIL
  REPO -->|"Persist events, favourites and inbox · JDBC"| DB
  K -->|"Deliver event and city context · Kafka"| PP
  PP -->|"Publish correlated suggestions · Kafka target"| K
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
    ST["View state<br/>loading, empty, partial, error, offline"]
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
| View state | React, TypeScript | Distinguishes first load, empty result, loading more, error with retry, and offline. |
| Viewport observer | IntersectionObserver | Loads the next page when the sentinel enters view. |
| Request guard | TypeScript, AbortController | Cancels stale requests and removes duplicate IDs across result pages. |

### Ultimo reuse to demonstrate (FE-U01/U02)

| Shared behaviour | First use | Second use |
|---|---|---|
| Common dialog via `useDialog` | Mobile search filter drawer | Booking cancellation confirmation |
| Common multi-select via `useMultiSelect` | Search amenities | Rating feedback options |
| Business paging via `usePagedResults` | Room Discovery card grid | Booking history grouped table |
| Business submit/wait/error via `useAsyncAction` | Booking checkout | Premium purchase |

