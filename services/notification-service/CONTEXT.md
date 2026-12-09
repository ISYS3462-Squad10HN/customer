# Notification Service

Delivery for authorised in-app inbox entries, SSE and transactional email. See the [agreed M2 boundary](../../architecture/notification-boundary.md). Identity, Commerce and Regional Engagement retain policy and event ownership.

## Inputs

- [Backend conventions](../CONTEXT.md).
- Versioned delivery intent, stable deduplication key and minimum recipient context once the contract is reviewed. Do not introduce a shared database or duplicate business rules.

## Process

Use the existing application/domain/adapters structure as features land. Persist delivery and inbox state in Notification's own database; its Redis is an evicting cache, not a source of truth. Keep recipient access checks at the inbox/SSE boundary. Add channel adapters and retry/replay behavior in feature work, not this bootstrap.

## Outputs and checks

Independently buildable JAR/image on private port 8086. Health probes and Eureka registration are bootstrap checks; this PR adds no public notification routes, email sending or feature topics.
