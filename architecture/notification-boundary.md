# M2 decision: Notification Service

The team agreed to a separate Notification Service for M2. The submitted [M1 service boundaries](../docs/decisions/ADR-002-customer-service-boundaries.md) remain unchanged. PR #33 adds only the scaffold shown in the [M2 C4 views](../docs/design/M2-C4-Views.md); review the browser and Kafka contracts before moving notification behavior.

| Owner | Keeps |
|---|---|
| Identity | Account lifecycle, activation-token generation and validation, authoritative contact and consent |
| Commerce | Booking and payment outcomes, Premium entitlement and expiry policy |
| Regional Engagement | Events, favourites, suggestion eligibility and timing, recipient eligibility for suggestions |
| Notification | Delivery orchestration, templates and channel adapters; inbox/read state, SSE fan-out, channel attempts, idempotency and retries |

Producer transactions persist their business change and delivery intent together in a local outbox when required. Notification consumes a reviewed, versioned event or intent and deduplicates it with a stable key per recipient and channel. Use the narrowest authorised contact projection or lookup; do not expose credentials, tokens or contact details to unrelated consumers. Booking confirmation follows a confirmed outcome, not a payment pending state. Notification never grants Premium or decides eligibility.

In-app records and delivery attempts are durable in Notification PostgreSQL. Redis is optional acceleration, not delivery or replay truth. Authorise inbox and SSE by authenticated customer; replay only that customer's records. Use bounded delivery retries with visible permanent failures. For SMTP, record relay acceptance separately from delivery (receipt is not guaranteed); document duplicate risk in the acknowledgement-loss window. Add other channels as adapters, not as new business services.

Keep the external SMTP relay outside the five VMs. No SMTP credentials, public inbox/SSE routes, business topics or cross-service permissions are added by the scaffold. Its local Kafka prefix is for bootstrap verification only. Production egress, the real contract, privacy/redaction, failure tests and exact C4/data-model updates belong to the implementation and deployment reviews.
