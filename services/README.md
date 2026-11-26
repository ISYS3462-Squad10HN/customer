# Backend microservices

One directory per microservice = one bounded context = one independently deployable container with its own database connection string (BE-U01…U03). Services communicate through Kafka (BE-U02); external REST traffic enters only through the API Gateway (BE-U05). Inter-service message contracts are defined in the squad [`api-contract`](https://github.com/ISYS3462-Group10HN/api-contract) repository; the decomposition below is the working architecture recorded for the Milestone 1 container diagram and is refined through ADRs as design progresses.

| Service | Bounded context | Owns (data stores) | Key requirements |
|---|---|---|---|
| `identity-service` | Identity and Profile | account directory, account shards, session Redis, route Redis, avatar storage | CP 2.1–2.3; CP-REG-U01…U03, CP-LOGIN-U01…U06, CP-PROFILE-U01/U02 |
| `discovery-service` | Room discovery | listing-source map (PostgreSQL), search-page and Kafka reply cache (Redis) | CP 2.4; CP-SEARCH-S01…M03 |
| `commerce-service` | Bookings, payments and Premium | orders, payments, memberships, outbox | CP 2.5 (subscription), 2.7; CP-SUB-S01/S02, CP-BOOK-S01/S02, CP-MONEY-S01…U04 |
| `event-service` | Regional Engagement | events, favourites, jobs, notifications | CP-EVENT-S01, M01…M03, U01…U03 |
| `review-service` | Reviews and rating statistics | review shards, archive, statistics cache | CP 2.6; CP-RATING-S01…S04, M01…M03, U01/U02 |

The API gateway and the Eureka registry are infrastructure, not business services, so they live in `infra/api-gateway` and `infra/service-registry`. Partner and payment adapters live inside the service that owns the use case ([ADR-002](../docs/decisions/ADR-002-customer-service-boundaries.md)).

Shared rules: no cross-service database access; no source-code imports across service directories (CONTRIBUTING.md); every service ships a Dockerfile and is defined in `infra/` Compose files (DEP-M02).
