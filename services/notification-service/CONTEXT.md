# Notification Service

### Inbox session (#281)

[Phong confirmed the Identity handoff](https://github.com/ISYS3462-Squad10HN/customer/issues/105#issuecomment-8253179206).
The adapter rejects cookies, authorization headers and the other service's
private credential even when the expected credential is present.

[Gateway #537](https://github.com/ISYS3462-Squad10HN/customer/pull/537)
removes browser credentials and supplies verified private headers. Keep
`notification.gateway-session.enabled`, Inbox and delivery off by default.
The Testing overlay requires separate signed deployment and acceptance.
Use the [Event identity fields](../event-service/CONTEXT.md#private-gateway-session-105)
with CUSTOMER only. Replace the Event credential with `X-Notification-Gateway`
matching the separate `GATEWAY_NOTIFICATION_SECRET`. Do not share keys.

Point the Notification Redis client at the Identity revocation store with
its own named read-only ACL user (`spring.data.redis.username`) and a separate
`spring.data.redis.password`. Specify host and port separately. A nonempty
`spring.data.redis.url` could override the credentials and prevents adapter
startup. Limit the reader to connection commands and
EXISTS on `identity:revoked:*`. Verify the ACL and endpoint with Phong before
activation. The adapter checks session and token together, including after
storage reads and before SSE hints. Expired or revoked sessions return 401.
An unavailable lookup returns 503 before streaming or closes an existing
stream. The lookup budget is two seconds. No request object is read on the
stream worker. Disable Inbox before removing the adapter.

The isolated Testing overlay enables the `revocationStore` readiness
indicator and disables the default Redis indicator. The check uses the same
restricted `EXISTS` permission as session verification and fails closed
after two seconds. The indicator is off by default.

Local fixture acceptance: `mvn -pl services/notification-service -am test`. The
loopback HTTP test uses the real adapter/controller with synthetic Redis/store
responses: recipient-scoped history, empty no-store 410, denied and unavailable
sessions, revocation during history and stream closure before private hints.
It does not provision or verify the Identity ACL or run signed Testing.

Delivery for authorised in-app inbox entries, SSE and transactional email. See the [agreed M2 boundary](../../architecture/notification-boundary.md). Identity, Commerce and Regional Engagement retain policy and event ownership.

## Inputs

- [Backend conventions](../CONTEXT.md).
- Versioned delivery intent, stable deduplication key and minimum recipient context once the contract is reviewed. Do not introduce a shared database or duplicate business rules.

## Process

See [delivery flows](Delivery-flows.md) for triggers, channels and remaining dependencies. NotificationStore records a producer intent, Inbox visibility and email work in one row. Only verified sessions may list or stream their own records. PostgreSQL owns durable history. The private Inbox adapter requires Redis for session revocation.

## Inbox responses (#281, #111)

Follow [listMyNotifications in the browser API](https://github.com/ISYS3462-Squad10HN/api-contract/blob/6fe856fe348dadb75f037b813569ce67f9e2c34e/API%20contracts/customer-portal.openapi.yaml)
for CP-EVENT-M03/U02 and CP-MONEY-M02. After eligibility and session checks,
the HTTP response adds a relative `searchPath` for each visible event suggestion.
For Seoul the path is `/search?city=Seoul&country=KR&cityCode=KR-SEL`. Encode
the city as UTF-8 query data. Other notices omit the link. Neither stored
intents nor live hints carry the URL.

When suggestion checks fail, keep unrelated booking notices available. If the
Inbox still cannot serve the page, return the same no-store JSON 503 as a
storage outage. Keep the cursor. Only an unavailable stream cursor for a
verified session triggers an empty no-store 410.

## Outputs and checks

Private port 8086. Delivery, Inbox and mail remain disabled by default. NotificationDeliveryTest exercises storage, replay, eligibility and relay attempts with fixtures. Health and discovery checks alone do not establish live delivery.
