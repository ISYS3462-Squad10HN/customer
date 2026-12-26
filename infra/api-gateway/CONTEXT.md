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

**Identity writes.** The gateway reads the full body of each allowed Identity POST, PATCH and DELETE before forwarding it. The limit is 16,384 bytes, including for chunked requests. Larger bodies get 413 `PAYLOAD_TOO_LARGE`. Omit `Content-Encoding` or use `identity`. Other encodings get 415 `UNSUPPORTED_MEDIA_TYPE`. These refusals never reach Identity. The auth limiter runs first.

**Answers by route.** The gateway adds these to Identity's own answers. Each has the contract's `ApiError` body. "Not declared" means that API contract `77f6065` does not list the status for that operation yet.

| Operation | 429 with `Retry-After` | 413, 415 | 503 | 504 |
|---|---|---|---|---|
| `POST /auth/registrations` | Declared | Not declared | Declared | Not declared |
| `POST /auth/activations` | Not declared | Not declared | Declared | Not declared |
| `POST /auth/activations/resend` | Declared | Not declared | Declared | Not declared |
| `POST /auth/sessions` | Declared | Not declared | Declared | Not declared |
| `POST /auth/tokens/refresh` | Not declared | Not declared | Declared | Not declared |
| `DELETE /auth/sessions/current` | Not declared | Not declared | Declared | Not declared |
| `POST /auth/password-resets`, `POST /auth/password-resets/confirm` | Declared | Not declared | Declared | Not declared |
| `GET /auth/sso/{provider}/authorization`, `GET /auth/sso/{provider}/callback` | Not declared | 413 only, not declared | Declared | Not declared |
| `POST /auth/sso/registrations` | Not declared | Not declared | Not declared | Not declared |
| `GET /customers/me` | Never sent | 413 only, not declared | Declared | Not declared |
| `PATCH /customers/me` | Never sent | Not declared | Declared | Not declared |

- **429, 413, 415:** refused before Identity saw the request. The same link, code or cookie still works after the wait.
- **503:** from the gateway, no Identity instance was reached and nothing happened. Identity can also answer 503 itself, and then the operation's own contract text applies.
- **504, 502 from nginx, or no answer:** unknown. The request may have been carried out, so the web app says that it could not confirm the result and never sends it again by itself.

**One dispatch.** The gateway sends each Identity request once. Nginx retries other requests on a second upstream, but not `/api/auth/`: an emailed link, a Google code and a refresh cookie work once, also when the request is a `GET`. [nginx-auth-replay.test.mjs](../../scripts/ci/nginx-auth-replay.test.mjs) loses the first answer and counts the requests.

**Source.** The limiter starts at the connection and goes left through `X-Forwarded-For`, but only past an address in `GATEWAY_TRUSTED_PEERS` and at most `GATEWAY_TRUSTED_PROXIES` times (default 2: the ingress, then the web container). It stops at the first address that is not listed. Anything further left was written by the client and is ignored. A short chain, or an entry that is no address, is counted for the proxy that sent it. An IPv6 customer counts as one /64.

List the proxies' own addresses, or a network that holds nothing else, separated by commas. Host names are refused, and so is a network that covers everyone. The list is empty by default. The header is then ignored, so all customers behind one proxy share one allowance, and the gateway logs a warning at startup. Do not list a network whose bridge address other callers can use: when Docker publishes the web container's port, every caller arrives from the bridge.

On Testing, cloudflared connects to nginx, and [testing.conf](../nginx/testing.conf) takes the visitor from `CF-Connecting-IP`. [https.conf.template](../nginx/https.conf.template) ignores that header, because customers connect to it directly. Both replace any `X-Forwarded-For` that the visitor sent.

**Capacity.** `GATEWAY_AUTH_REQUESTS_PER_MINUTE` changes the allowance. Each process tracks up to 10,000 sources. When every slot has accepted a request in the last 60 seconds, new sources get 429 with `Retry-After` rounded up to the next available slot. Tracked sources keep their remaining allowance. Refusals never extend a window.

**Restarts and replicas.** Use one gateway for this process-local limit. A restart clears all counters. To preserve the window during a planned restart, pause auth traffic at ingress until 60 seconds after the last acceptance. Each additional replica has a separate allowance. Continuous enforcement across unplanned restarts or multiple replicas requires shared limits before rollout.

The `commerce` and `commerce-demo` profiles are off by default. `commerce` routes Stripe webhooks and the signed-in Commerce paths. `commerce-demo` replaces it with the same routes plus the fixture catalogue and `/api/demo/**`, so change both files together. Both strip browser-supplied customer and gateway headers. The `IdentitySession` filter checks the Identity token and revocation through a read-only `redis-identity` ACL user. An unavailable revocation store returns 503. Protected Commerce routes forward the verified `X-Customer-Id` with a private `X-Commerce-Gateway` credential. Keep demo routes on loopback. The limits for signed-in customers (120 a minute) and other anonymous requests (60 a minute) are still open in [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19).
