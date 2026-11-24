# Six assessed C4 views

Proposed Customer Portal baseline. The two container views show runtime structure. Each of the four component views opens one scope. Arrows crossing the scope connect to adjacent containers or external systems. See the design report for shared decisions and operational limits.


The backend and frontend are separate systems on separate machines. Neither is embedded in the other.

## Backend container diagram

Everything inside the boundary belongs to Customer Portal. Provider Portal, the PMS and the external services are shown as single boxes.

```mermaid
flowchart TB
  WEB["CP web app<br/>React SPA"]
  subgraph CP["Customer Portal backend"]
    GW["API gateway<br/>Spring Cloud Gateway<br/>JWE check, rate limit, login circuit breaker"]
    SD["Service registry<br/>Eureka, credentials required"]
    ID["Identity and Profile service<br/>Spring Boot, 2 instances"]
    DS["Discovery service<br/>Spring Boot"]
    CO["Commerce service<br/>Spring Boot"]
    EN["Regional Engagement service<br/>Spring Boot"]
    RV["Reviews service<br/>Spring Boot, 2 instances"]
    K[("Kafka broker<br/>KRaft, SASL/SCRAM")]
    IDDB[("Account directory + account shards A and B<br/>PostgreSQL")]
    SEC[("Security Redis<br/>revoked tokens, login failures")]
    CACHE[("Cache Redis<br/>email-to-shard routes, search pages")]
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

  WEB -->|"HTTPS REST, SSE"| GW
  STRIPE -->|"HTTPS signed webhook"| GW
  GW -->|"Lookup healthy instances"| SD
  GW -->|"REST to discovered instance"| ID
  GW -->|"REST to discovered instance"| DS
  GW -->|"REST to discovered instance"| CO
  GW -->|"REST/SSE via discovered instance"| EN
  GW -->|"REST to discovered instance"| RV
  GW -->|"Check revocation"| SEC
  ID & DS & CO & EN & RV <-->|"Kafka"| K
  ID --> IDDB
  ID --> SEC
  ID --> CACHE
  ID --> OBJ
  DS --> CACHE
  CO --> COD
  EN --> END
  RV --> RVD
  K <-->|"Kafka request/reply and events"| PP
  K <-->|"Kafka: partner listings and agreed cross-squad operations"| PMS
  CO -->|"HTTPS"| STRIPE
  ID -->|"OpenID Connect"| GOOGLE
  ID & CO & EN -->|"SMTP"| MAIL
```

| Container | Responsibility | Technology | Talks over |
|---|---|---|---|
| API gateway | Single entry point. Checks the JWE and revocation, applies rate limits, routes through Eureka, opens the breaker when no Identity instance is healthy | Spring Cloud Gateway, Resilience4j | REST, SSE |
| Service registry | Keeps the list of healthy instances. Every service registers and sends heartbeats; clients must authenticate to register or read. These arrows are left out of the diagram to keep it readable | Eureka | HTTP |
| Identity and Profile | Registration, activation, login, SSO, sessions, lockout, profile, shard routing and moves, avatars | Spring Boot | REST in, Kafka out |
| Discovery | Requests the local catalogue from PP and published partner listings from PMS; caches result pages for 60 seconds | Spring Boot | REST in, Kafka to PP and PMS |
| Commerce | Premium purchase and expiry, checkout, payment outcomes, cancellations and booking history | Spring Boot | REST in, Kafka to PP and internal, HTTPS to Stripe |
| Regional Engagement | Events, favorites, suggestion jobs, notifications and the live stream | Spring Boot | REST and SSE in, Kafka to PP and internal |
| Reviews | Reviews, archive, feedback options, statistics for PP and the PMS | Spring Boot | REST in, Kafka to PP and PMS |
| Kafka broker | Carries every service-to-service and partner message | Apache Kafka | Kafka |

### Internal Kafka topics

| Topic | Producer | Consumers | Why |
|---|---|---|---|
| `cp.commerce.booking-events` | Commerce | Reviews, Engagement | Reviews learns which stays can be reviewed and from when. Engagement creates booking notifications |
| `cp.commerce.membership-events` | Commerce | Engagement, Identity | Premium started or expired, for event access and the profile view |
| `cp.identity.contact.request` / `.reply` | Engagement | Identity | Email address for a notification, only when needed |

## Frontend container diagram

The web app is a static bundle served from its own machine. It holds no secrets and talks to the backend only through the gateway.

```mermaid
flowchart TB
  U["Customer or event administrator<br/>Browser"]
  subgraph FE["Customer Portal frontend (Machine 3)"]
    NG["Static web server<br/>nginx, serves the built bundle,<br/>sets security headers"]
    SPA["Single-page app<br/>React, TypeScript, Vite<br/>feature packages: identity, discovery, booking,<br/>membership, events, reviews, notifications<br/>session in memory, server data in TanStack Query"]
  end
  GW["CP API gateway"]
  GOOGLE["Google sign-in page"]
  STRIPE["Stripe Checkout and Elements"]
  CDN["Image hosting<br/>room images, logos, avatars"]

  U -->|"HTTPS"| NG
  NG -->|"Delivers JS, CSS, HTML"| SPA
  SPA -->|"HTTPS REST with JWE bearer"| GW
  SPA -->|"SSE stream with JWE bearer"| GW
  SPA -->|"Browser redirect"| GOOGLE
  SPA -->|"Card entry in Stripe iframe"| STRIPE
  SPA -->|"HTTPS GET"| CDN
```

| Container | Responsibility | Technology |
|---|---|---|
| Static web server | Serves the bundle, falls back to `index.html` for client routes, adds CSP and HSTS headers | nginx |
| Single-page app | All screens. Each feature package keeps UI, hooks and services in separate files. The session (access token, customer, role) lives in a Zustand store in memory, never in localStorage; the refresh token is an HttpOnly cookie the app cannot read. Server data is cached by TanStack Query | React, TypeScript, Vite, Zustand, TanStack Query |

Card details go straight from the browser to Stripe's iframe, so they never touch CP.

## Deployment (Ultimo, five machines)

| Machine | Runs |
|---|---|
| 1. Backend A | Identity instance 1, Discovery, Commerce, Reviews instance 1, account shard A, review shard 1, Commerce DB, security Redis |
| 2. Backend B | Identity instance 2, Regional Engagement, Reviews instance 2, account directory, account shard B, review shard 2, Engagement DB, cache Redis, MinIO |
| 3. Frontend | nginx with the web app |
| 4. Infrastructure, shared with PP | Kafka, API gateway, Eureka, and a PP test fixture when used for local validation |
| 5. PMS, shared across squads | PMS service and its database |

Every service, database and cache runs in Docker, one Compose stack per machine. The two Identity and Reviews instances sit on different machines, to tolerate instance failures when the relevant databases, directory and cache are reachable. Machine 4 is a single point of failure for Kafka and the gateway.



Inside two backend services and two frontend components. Containers outside the one being shown appear as plain boxes.

## Backend 1: Commerce service

Handles Premium purchase, checkout, cancellation and booking history. External system: Stripe. Partner: Provider Portal. The held-funds and release steps describe the optional escrow variant. The standard payment, return-payout and booking states still need a shared contract.

```mermaid
flowchart TB
  GW["API gateway"]
  subgraph C["Commerce service"]
    BC["Booking controller<br/>REST"]
    MC["Membership controller<br/>REST"]
    WH["Stripe webhook controller<br/>REST, signature check"]
    CK["Checkout use case<br/>capacity check, price check, capture"]
    CN["Cancellation use case"]
    MS["Membership use case<br/>activate, expire"]
    ES["Escrow workflow<br/>authorize, capture, release, payout, refund"]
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
  BC --> CK & CN
  MC --> MS
  WH --> ES
  WH --> MS
  CK --> PPA
  CK --> ES
  CN --> PPA
  ES --> PA
  ES --> REPO
  MS --> REPO
  EXP --> MS
  OH --> ES
  OH --> REPO
  PPA --> REPO
  PPA <-->|"Kafka booking reply and status"| K
  REPO --> DB
  OB --> K
  K -->|"booking-outcome"| OH
  PA -->|"HTTPS"| STRIPE
  K <-->|"Kafka"| PP
  K -->|"booking and membership events"| EN
```

| Component | Responsibility | Technology | Channel |
|---|---|---|---|
| Booking and membership controllers | Validate input, take the customer from the token, enforce the Idempotency-Key | Spring Web | REST |
| Webhook controller | Verify the Stripe signature on the raw body and drop repeated event IDs | Spring Web | HTTPS webhook |
| Checkout use case | rooms ≤ adults + children, price and discount check with PP, capture, then reservation request | Java | In-process |
| Escrow workflow | One state machine for each payment step, so nothing is shown as paid before it is | Java | In-process |
| Outcome handler | Applies PP decisions in revision order and starts release or refund | Spring Kafka listener | Kafka |
| Provider Portal adapter | Builds requests, waits for the correlated reply, resends on timeout | Spring Kafka | Kafka request/reply |
| Stripe adapter | Calls Stripe with stable idempotency keys | Stripe Java SDK | HTTPS |
| Outbox relay | Publishes rows written in the same transaction as the state change | Spring Kafka | Kafka |
| Expiry scheduler | Ends Premium at `validUntil`, sends the expiry email, publishes the change | Spring Scheduling | In-process, Kafka |

## Backend 2: Regional Engagement service

Handles events, favourites, suggestion delivery and notifications. External system: email. Partner: Provider Portal. This draft includes the optional two-month scheduler. Confirm the Provider event exchange before implementing the required favourite-to-notification flow.

```mermaid
flowchart TB
  GW["API gateway"]
  subgraph E["Regional Engagement service"]
    EC["Event controller<br/>REST, admin role"]
    FC["Favorite controller<br/>REST, Premium only"]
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
  EC --> EP
  FC --> EP
  EP --> ENT
  FC --> SCH
  EC --> SCH
  SCH --> REPO
  JOB --> REPO
  JOB -->|"event-suggestion.request via outbox"| K
  K -->|"event-suggestion.reply"| SC
  SC --> RC
  RC --> ENT
  RC --> NS
  NS --> REPO
  NS -->|"SSE"| NC
  NS -->|"SMTP"| MAIL
  REPO --> DB
  K <-->|"Kafka"| PP
  CO -->|"membership and booking events"| K
  K --> ENT
```

| Component | Responsibility | Technology | Channel |
|---|---|---|---|
| Event, favorite and notification controllers | Admin CRUD, Premium-only favorites, inbox and live stream | Spring Web | REST, SSE |
| Entitlement policy and projection | Answers "is this customer Premium right now" from a local copy of membership events | Java, Spring Kafka | Kafka |
| Favorite scheduler | Works out the cutoff in the event's time zone and stores the job | Java `java.time` | In-process |
| Due-job runner | Sends requests for jobs that are due; locks rows so two instances never send twice | Spring Scheduling, `SELECT … FOR UPDATE SKIP LOCKED` | Kafka |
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
  GW["CP API gateway"]

  SP --> FB
  SP --> UH
  PR --> RH
  FB --> HS
  UH --> HP
  HP -->|"injected loader"| SV
  RH --> SV
  SV --> HTTP
  HTTP -->|"HTTPS GET /providers/search, /providers/{id}/rooms"| GW
```

| Component | Layer | Responsibility |
|---|---|---|
| SearchPage, ProviderRoomsPage, FilterBar | UI | Rendering and user input only. Responsive grid for desktop and mobile (CP-SEARCH-M03) |
| useProviderSearch, useProviderRooms | Hook | Keep filters in the URL, call the service, expose loading, empty, error and data states |
| discoveryService | Service | The only code that knows the endpoint paths and response shapes |
| Shared HTTP client | Service | One helper for all REST verbs; adds the token, refreshes on 401 once, maps errors |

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

  RV -->|"renderItem, loader"| PH
  BH -->|"renderItem, loader"| PH
  PH --> CUR & ST & OBS & DED
  DED --> LOADER
```

| Element | Responsibility |
|---|---|
| usePagedResults | Returns `items`, `status`, `loadMore` and `retry`. Callers decide how items look |
| Cursor state | Remembers the opaque cursor and whether more pages exist (CP-SEARCH-M02) |
| View state | Distinguishes first load, empty result, loading more, error with retry, and offline |
| Viewport observer | Loads the next page when the sentinel scrolls into view |
| Request guard | Aborts a request when filters change and removes duplicate IDs across pages |

For FE-U01, two common elements reuse dialog focus/dismissal and selectable filter behaviour across search and bookings. Two business behaviours reuse paged results in search and booking history, and submit/wait/error behaviour in Premium and booking checkout. The other headless pieces follow the same pattern: `useDialog` and `useMultiSelect` for common UI elements, and `useAsyncAction` for the pay-and-wait flow shared by booking checkout and Premium checkout.

