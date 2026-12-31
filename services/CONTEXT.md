# Backend services

## Inputs

- Reference: [architecture and contracts](../architecture/CONTEXT.md) and [local build](../BOOTSTRAP.md).
- Working: the feature issue, scoped contract and fixtures.

| Module | Owner | Data stores (BE-U03) |
|---|---|---|
| [identity-service](identity-service/CONTEXT.md) | Accounts, profiles and sessions | Account directory and shards (PostgreSQL), session Redis, route Redis. Avatars are in the shards |
| [discovery-service](discovery-service/CONTEXT.md) | Provider search and room details | Listing-source map (PostgreSQL), search-page and Kafka reply cache (Redis) |
| [commerce-service](commerce-service/CONTEXT.md) | Orders, Premium and payment operations | Orders, payments, memberships and outbox (PostgreSQL), Kafka reply cache (Redis) |
| [event-service](event-service/CONTEXT.md) | Events, favourites and suggestion eligibility | Events, favourites and jobs (PostgreSQL), event-page cache (Redis) |
| [notification-service](notification-service/CONTEXT.md) | In-app inbox, SSE and channel delivery (proposed M2 split) | Inbox and delivery attempts (PostgreSQL), ephemeral cache (Redis) |
| [review-service](review-service/CONTEXT.md) | Eligibility, reviews and ratings | Review shards and archive (PostgreSQL), statistics cache (Redis) |

## Process

1. Open the owning module's CONTEXT. Use its domain and application packages for business rules and adapters for REST, Kafka, gateways and storage.
2. Keep its migrations and tests with it. Treat contract payloads as boundary types and avoid cross-service database access.
3. Use the affected module's Maven selector and CI evidence. Treat other services as network peers with independent builds and images.

## Outputs

A runnable JAR, feature tests and owned migrations where required.

## Check

Run Maven verify from the root for the selected module, and exercise the feature's retry and failure cases.
