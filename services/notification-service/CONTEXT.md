# Notification Service

Delivery for authorised in-app inbox entries, SSE and transactional email. See the [agreed M2 boundary](../../architecture/notification-boundary.md). Identity, Commerce and Regional Engagement retain policy and event ownership.

## Inputs

- [Backend conventions](../CONTEXT.md).
- Versioned delivery intent, stable deduplication key and minimum recipient context once the contract is reviewed. Do not introduce a shared database or duplicate business rules.

## Process

See [delivery flows](Delivery-flows.md) for triggers, channels and remaining dependencies. NotificationStore records a producer intent, Inbox visibility and email work in one row. Only verified sessions may list or stream their own records. Redis is optional.

## Outputs and checks

Private port 8086. Delivery, Inbox and mail remain disabled by default. NotificationDeliveryTest exercises storage, replay, eligibility and relay attempts with fixtures. Health and discovery checks alone do not establish live delivery.
