# ADR-001: Single team repository with per-service separation (team monorepo)

- **Status:** Accepted (team default — ratify or supersede at Sprint 0 review)
- **Date:** 2026-11-20
- **Deciders:** Customer Portal team; recorded during repository initialization
- **Supersedes:** none

## Context

The Customer Portal targets the Ultimo backend level: microservices with bounded contexts (BE-U01), Kafka-based inter-service communication (BE-U02), and database-per-service with per-service connection strings (BE-U03). The Common Requirements constrain repository organization only at the squad level: one organization containing the API contract repository and the project repositories of both teams (TW-S02). The requirements do not prescribe a mapping between microservices and source repositories.

Two candidate structures were considered:

1. **Team monorepo** — one `customer` repository with one top-level directory per microservice, each independently containerized.
2. **Repository per microservice** — 8–10 separate repositories under the squad organization.

## Decision

Use the team monorepo (option 1): `customer/services/<service-name>/` for each microservice, `apps/web/` for the React application, `infra/` for deployment configurations. Each service directory must remain independently buildable and deployable: own Dockerfile, own database connection string, own bounded context — no shared source code between services except versioned contract artifacts (`api-contract` repository schemas).

## Consequences

- GitHub contribution evidence (TW-E01, M2-D01) is concentrated in one repository, making per-member activity directly visible for the contribution declaration and the teamwork rubric criterion (regular, significant activity).
- Cross-service changes are atomic commits, keeping `customer` consistent with the tagged versions of the shared `api-contract`.
- Repository, CI and Docker Compose management overhead stays proportional to a five-person team.
- Constraint accepted: service directories must be disciplined — a service directory may only be modified through reviewed pull requests, and services must not import code from sibling services (enforced by review per BE-U01 bounded-context separation).
- Superseding this ADR with repository-per-microservice later requires a new ADR documenting the migration of history and contribution evidence.

## Affected requirements / contract entries

TW-S02, TW-E01, M2-D01, BE-U01, BE-U02, BE-U03, DEP-M02, DEP-U01…U05.
