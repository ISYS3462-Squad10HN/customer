# partner-adapter

Partner (Provider Portal) and cross-ecosystem PMS integration bounded context (INT-U01…U03, BE-U09).

- **Responsibilities:** consumes internal Kafka service requests, routes each exchange to the agreed partner interface, and publishes the correlated response on the receive channel (INT-U02); resends failed requests per the integration policy (INT-U03); checks PMS provider entitlement for cross-ecosystem operations (BE-U09, PP-PMS).
- **Mixed-level arrangement:** where PP implements a lower integration level than CP's Ultimo target, this adapter bridges CP-internal Kafka traffic to PP's actual REST APIs where offered, and to clearly identified standalone mock implementations for functionality PP cannot deliver (lecturer-approved arrangement recorded in the API contract). Mocks mirror the production request/response schemas so implementations switch without changes to CP services.
- **Guarantees:** correlation ID matching, retry with persisted idempotency results so repeated delivery cannot duplicate bookings or charges, distinction between business rejection, timeout, and unavailability.
- **Data stores:** none authoritative — request/response log for reconciliation only.
- **Contract tests:** the same scenarios run against the mock and the real partner interface.
