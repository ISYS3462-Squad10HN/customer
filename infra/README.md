# infra

Containerization and deployment configuration for the Customer Portal subsystem.

- **Containerization:** every microservice, database, cache and the frontend is dockerized (DEP-M02); Docker Compose defines the full subsystem per environment.
- **Ultimo machine allocation (DEP-U01…U05):** Machines 1–2 — backend microservices (databases/caches optionally co-hosted); Machine 3 — frontend; Machine 4 — Kafka, API Gateway, service discovery (shared with PP); Machine 5 — shared Property Management System with partner squad. Kubernetes orchestration is the bonus item (DEP-U06).
- **Environments:** per-service connection strings are injected per environment; no credentials in source.
- Deployment evidence is a Milestone 2 requirement; the Deployment board stage is exempt for Milestone 1.
