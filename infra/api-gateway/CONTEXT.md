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

Run the module with the root Maven reactor, then verify the feature and abnormal path. Start with health only. The disposable E2E overlay routes Commerce readiness through Eureka and Spring Cloud LoadBalancer. Its failover check stops one of two Commerce replicas. The public `GET /api/providers/search`, `GET /api/providers/{providerId}/rooms` and `GET /api/providers/{providerId}/rooms/{roomId}` routes resolve Discovery and strip browser credentials. The public `GET /api/reviews/feedback-options` route resolves Reviews through the same readiness-aware load balancer and strips browser credentials.

The `commerce` and `commerce-demo` profiles are off by default. `commerce` routes Identity sessions, Stripe webhooks and the signed-in Commerce paths. `commerce-demo` replaces it with the same routes plus the fixture catalogue and `/api/demo/**`, so change both files together. Both strip browser-supplied customer and gateway headers. The `IdentitySession` filter checks the Identity token and revocation through a read-only `redis-identity` ACL user. An unavailable revocation store returns 503. Protected Commerce routes forward the verified `X-Customer-Id` with a private `X-Commerce-Gateway` credential. Keep demo routes on loopback and add authentication rate limits before any deployment.
