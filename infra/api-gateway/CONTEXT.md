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

**Identity writes.** The gateway reads the full body of each allowed Identity POST, PATCH and DELETE before forwarding it. The limit is 16,384 bytes, including for chunked requests. Larger bodies get 413 `PAYLOAD_TOO_LARGE`. Omit `Content-Encoding` or use `identity`. Other encodings get 415. These refusals never reach Identity. The auth limiter runs first. The public contract and client handling for gateway errors still need agreement.

**Source.** The limiter starts at the connection and goes left through `X-Forwarded-For`, but only past an address in `GATEWAY_TRUSTED_PEERS` (default: loopback and the private ranges) and at most `GATEWAY_TRUSTED_PROXIES` times (default 2). So it stops at the first address outside those networks. Anything further left was written by the client and is ignored. A short chain, or an entry that is no address, is counted for the proxy that sent it. An IPv6 customer counts as one /64. A proxy that replaces the header with its own peer hides the customer: behind `infra/nginx/https.conf.template`, a tunnel's customers all share one allowance until that proxy reads the tunnel's client address. Which path Testing uses still has to be confirmed.

**Capacity.** `GATEWAY_AUTH_REQUESTS_PER_MINUTE` changes the allowance. Each process tracks up to 10,000 sources. When every slot has accepted a request in the last 60 seconds, new sources get 429 with `Retry-After` rounded up to the next available slot. Tracked sources keep their remaining allowance. Refusals never extend a window.

**Restarts and replicas.** Use one gateway for this process-local limit. A restart clears all counters. To preserve the window during a planned restart, pause auth traffic at ingress until 60 seconds after the last acceptance. Each additional replica has a separate allowance. Continuous enforcement across unplanned restarts or multiple replicas requires shared limits before rollout.

The `commerce` and `commerce-demo` profiles are off by default. `commerce` routes Stripe webhooks and the signed-in Commerce paths. `commerce-demo` replaces it with the same routes plus the fixture catalogue and `/api/demo/**`, so change both files together. Both strip browser-supplied customer and gateway headers. The `IdentitySession` filter checks the Identity token and revocation through a read-only `redis-identity` ACL user. An unavailable revocation store returns 503. Protected Commerce routes forward the verified `X-Customer-Id` with a private `X-Commerce-Gateway` credential. Keep demo routes on loopback. The limits for signed-in customers (120 a minute) and other anonymous requests (60 a minute) are still open in [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19).
