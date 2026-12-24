# api-gateway

Browser REST and SSE ingress, eventual authentication and route policy.

C4: [API gateway container](../../docs/design/M2-C4-Views.md#backend-container-diagram). Inbound from the SPA, Stripe webhooks and the Google SSO callback.

## Inputs

- [Infrastructure contract](../CONTEXT.md) and [architecture and API references](../../architecture/CONTEXT.md).
- Open the operation, event or data invariant affected by the issue. Read its own schema and fixtures.

## Process

1. Keep infrastructure behaviour in this module and domain rules in the owning service.
2. Verify readiness and restrict the process to its intended network boundary.
3. Keep initial health checks independent of undeployed dependencies. Add readiness for required adapters as they go live.

## Outputs

Runnable JAR, code for the issue, and acceptance evidence. The local port is 8080.

## Check

Run the module with the root Maven reactor, then verify the feature and abnormal path. Start with health only. The disposable E2E overlay routes Commerce readiness through Eureka and Spring Cloud LoadBalancer. Its failover check stops one of two Commerce replicas. The public `GET /api/reviews/feedback-options` route resolves Reviews through the same readiness-aware load balancer and strips browser credentials.

Every profile routes the contract's `/auth` operations to Identity: registration, activation, sign-in, refresh, sign-out, password reset and SSO. Identity answers 404 for an operation it has not enabled. One source address gets 10 requests to `/api/auth` in any 60 seconds (BE-U04). Beyond that the answer is 429 `RATE_LIMITED` with `Retry-After`. If no Identity instance can be reached, the answer is 503 at once. If a request was sent but not answered within 12 seconds, it is 504, because it may still have gone through. `GET` and `PATCH /api/customers/me` go to Identity in the same way, outside that limit, and Identity checks the access token itself.

The limit counts the address that the ingress puts in `X-Forwarded-For`, two proxies before the gateway (`GATEWAY_TRUSTED_PROXIES`). Values a browser adds do not count, and an IPv6 customer counts as one /64. Behind a tunnel, configure the ingress to read the tunnel's client address first. Otherwise all customers share one limit. `GATEWAY_AUTH_REQUESTS_PER_MINUTE` changes the limit. Counters stay in each gateway's memory: a restart clears them, and a second gateway allows another 10.

The `commerce` and `commerce-demo` profiles are off by default. `commerce` routes Stripe webhooks and the signed-in Commerce paths. `commerce-demo` replaces it with the same routes plus the fixture catalogue and `/api/demo/**`, so change both files together. Both strip browser-supplied customer and gateway headers. The `IdentitySession` filter checks the Identity token and revocation through a read-only `redis-identity` ACL user. An unavailable revocation store returns 503. Protected Commerce routes forward the verified `X-Customer-Id` with a private `X-Commerce-Gateway` credential. Keep demo routes on loopback. The limits for signed-in customers (120 a minute) and other anonymous requests (60 a minute) are still open in [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19).
