# Backend microservices

One directory per microservice = one bounded context = one independently deployable container with its own database connection string (BE-U01…U03). Services communicate through Kafka (BE-U02); external REST traffic enters only through the API Gateway (BE-U05). Inter-service message contracts are defined in the squad [`api-contract`](https://github.com/ISYS3462-Group10HN/api-contract) repository; the decomposition below is the working architecture recorded for the Milestone 1 container diagram and is refined through ADRs as design progresses.

| Service | Bounded context | Owns (data stores) | Key requirements |
|---|---|---|---|
| `api-gateway` | Edge routing | none (stateless) | BE-U04, BE-U05, BE-U06, BE-U07, BE-U08 |
| `service-discovery` | Instance registry | registry store | BE-U06, BE-U07 |
| `identity-service` | Customer identity & accounts | account shards + routing cache | CP 2.1, 2.2, 2.3; CP-REG-U01…U03, CP-LOGIN-U01…U06, CP-PROFILE-U01/U02 |
| `booking-coordination-service` | Search & booking coordination | booking requests/outcomes | CP 2.4, 2.7; CP-SEARCH-S01…M03, CP-BOOK-S01…S02, CP-MONEY-U02 |
| `payment-service` | Payments & membership | payment orders, subscription state | CP-MONEY-U01…U04, CP-SUB-S01/S02 |
| `review-service` | Reviews & rating statistics | review shards + archive | CP 2.6; CP-RATING-S01…S04, M01…M03, U01/U02 |
| `event-service` | Regional events & notifications | events, favorites, notification state | CP-EVENT-S01, M01…M03, U01…U03 |
| `partner-adapter` | Partner & PMS integration | none (routing/translation) | INT-U01…U03, BE-U09; mock policy per lecturer clarification |

Shared rules: no cross-service database access; no source-code imports across service directories (CONTRIBUTING.md); every service ships a Dockerfile and is defined in `infra/` Compose files (DEP-M02).
