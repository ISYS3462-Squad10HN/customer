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

Every profile routes the contract's `/auth` operations to Identity: registration, activation, sign-in, refresh, sign-out, password reset and SSO. Identity answers 404 for an operation it has not enabled. One source address gets 10 requests to `/api/auth` in any 60 seconds (BE-U04). Beyond that the answer is 429 `RATE_LIMITED` with `Retry-After`. If no Identity instance can be reached, the answer is 503 at once. If a request was sent but not answered within 12 seconds, it is 504, because it may still have gone through. `GET` and `PATCH /api/customers/me` go to Identity in the same way, outside that limit, and Identity checks the access token itself. So do `PUT /api/customers/me/avatar` and the picture links it returns, `GET /api/customers/avatars/{link}`. Those links carry their own proof, because an image element sends no access token.

**General limits (BE-U04).** Every route except `/api/auth` and `/api/webhooks` has two more limits for any 60 seconds: 120 requests for one signed-in customer, whatever their address, and 60 for one source address otherwise. Beyond that the answer is the same 429 with `Retry-After`. The [contract at 612c86a6](https://github.com/ISYS3462-Squad10HN/api-contract/blob/612c86a69b6309b6ecce6c085358e8a5c9383bf2/API%20contracts/customer-portal.openapi.yaml) declares it for every limited operation ([API #56](https://github.com/ISYS3462-Squad10HN/api-contract/pull/56)). `GATEWAY_CUSTOMER_REQUESTS_PER_MINUTE` and `GATEWAY_ANONYMOUS_REQUESTS_PER_MINUTE` change the two limits. Set `GATEWAY_TRUSTED_PEERS` first: while it is empty, all visitors behind one proxy share the 60.

Signed in means the same as for `IdentitySession` below: a token from Identity with the customer role that is neither expired nor revoked. Any other token counts by address, so it cannot spend a customer's allowance. That includes every token while the revocation store cannot be read, and in a profile without the Identity key. The limit never admits a session. The route still answers 401, 403 or 503 itself. Each request with a valid token asks the revocation store once for the limit and once more on a protected route. While that store does not answer, each question can take its full timeout of two seconds.

**Identity writes.** The gateway reads the full body of each allowed Identity POST, PATCH and DELETE before forwarding it. The limit is 16,384 bytes, including for chunked requests. Larger bodies get 413 `PAYLOAD_TOO_LARGE`. Omit `Content-Encoding` or use `identity`. Other encodings get 415 `UNSUPPORTED_MEDIA_TYPE`. These refusals never reach Identity. The auth limiter runs first. An avatar is the exception: the gateway refuses a declared length above 5 MB with 413 and otherwise passes the bytes on as they arrive. Identity counts them. Nginx allows 5 MB for that path only.

**Answers by route.** The gateway follows the same [contract at 612c86a6](https://github.com/ISYS3462-Squad10HN/api-contract/blob/612c86a69b6309b6ecce6c085358e8a5c9383bf2/API%20contracts/customer-portal.openapi.yaml). The responses below use `ApiError`. See [Testing sign-in](../testing-cd/README.md#testing-sign-in) for the separate Identity prerequisites.

| Gateway response | Applicable operations |
|---|---|
| 429 with `Retry-After` | All `/auth` operations, with their own limit. The profile operations under `/customers/me` have the general limits. |
| 413 | All 14 operations. GET and the picture upload check only the declared length. Other writes check the complete body. |
| 415 | POST, PATCH and DELETE only. |
| 503 and 504 | All 14 operations. |

- **429, 413, 415** mean the gateway refused the request before Identity saw it. Respect any retry delay and check that the credential is still valid.
- **503:** from the gateway, no Identity instance was reached and nothing happened. Identity can also answer 503 itself, and then the operation's own contract text applies.
- **504, 502 from nginx, or no answer:** unknown. The request may have been carried out, so the web app says that it could not confirm the result and never sends it again by itself.
- **Google callback** (`GET /auth/sso/{provider}/callback`): the gateway passes on Identity's 409 `EMAIL_TAKEN` when the Google email already has an account ([contract at d343de03](https://github.com/ISYS3462-Squad10HN/api-contract/blob/d343de03/API%20contracts/customer-portal.openapi.yaml), [API #51](https://github.com/ISYS3462-Squad10HN/api-contract/pull/51)). This is a final answer: nobody is signed in and no account is linked. The web app says so and offers the normal sign-in.
- **Google registration** (`POST /auth/sso/registrations`): after a 503, a 504, a 502 without a usable answer or a lost connection, an account may already exist. The web app closes the form and starts a new Google sign-in. It asks for the details again only if that callback returns `REGISTRATION_REQUIRED`.

**One dispatch.** Each handling gateway attempt dispatches to Identity at most once. Nginx retries other requests on a second upstream, but not `/api/auth/`: an emailed link, a Google code and a refresh cookie work once, also when the request is a `GET`. [nginx-auth-replay.test.mjs](../../scripts/ci/nginx-auth-replay.test.mjs) loses the first answer and counts the requests. The upload of a profile picture is not sent again either, because nginx would repeat a `PUT`. [nginx-picture.test.mjs](../../scripts/ci/nginx-picture.test.mjs) counts those.

**Picture links.** Whoever has the link of a profile picture can open it for five minutes, so no log may contain it. When such a request fails, `PictureLinkFilter` logs only the type of the failure, and nginx logs the path as `/api/customers/avatars/[hidden]`. `application.yml` holds back the loggers that print the path of every request at `DEBUG` or `TRACE`, also when `root` is turned up. Do not turn those up where real customers are.

**Source.** The limiter starts at the connection and goes left through `X-Forwarded-For`, but only past an address in `GATEWAY_TRUSTED_PEERS` and at most `GATEWAY_TRUSTED_PROXIES` times (default 2: the ingress, then the web container). It stops at the first address that is not listed. Anything further left was written by the client and is ignored. A short chain, or an entry that is no address, is counted for the proxy that sent it. An IPv6 customer counts as one /64.

List the proxies' own addresses, or a network that holds nothing else, separated by commas. Production lists addresses only. Host names are refused, and so is a network that covers everyone. The list is empty by default. The header is then ignored, so all customers behind one proxy share one allowance, and the gateway logs a warning at startup. Do not list a network whose bridge address other callers can use: when Docker publishes the web container's port, every caller arrives from the bridge.

On Testing, cloudflared connects to nginx, and [testing.conf](../nginx/testing.conf) takes the visitor from `CF-Connecting-IP`. [https.conf.template](../nginx/https.conf.template) does the same only for connections from the one address in `ROOMSCANNER_TUNNEL_ADDRESS`, and ignores the header by default. Both replace any `X-Forwarded-For` that the visitor sent.

**Capacity.** `GATEWAY_AUTH_REQUESTS_PER_MINUTE` changes the allowance of `/api/auth`. Each of the three limits tracks up to 10,000 sources or customers in each process. When every slot has accepted a request in the last 60 seconds, new sources get 429 with `Retry-After` rounded up to the next available slot. Tracked sources keep their remaining allowance. Refusals never extend a window.

**Restarts and replicas.** Use one gateway for these process-local limits. A restart clears all counters. To preserve the window during a planned restart, pause auth traffic at ingress until 60 seconds after the last acceptance. Each additional replica has a separate allowance. Continuous enforcement across unplanned restarts or multiple replicas requires shared limits before rollout.

The `commerce` and `commerce-demo` profiles are off by default. `commerce` routes Stripe webhooks and the signed-in Commerce paths. `commerce-demo` replaces it with the same routes plus the fixture catalogue and `/api/demo/**`, so change both files together. Both strip browser-supplied customer and gateway headers. The `IdentitySession` filter checks the Identity token and revocation through a read-only `redis-identity` ACL user. An unavailable revocation store returns 503. A token that expires while a successful revocation check is pending receives 401 and is not forwarded. Protected Commerce routes forward the verified `X-Customer-Id` with a private `X-Commerce-Gateway` credential. Keep demo routes on loopback. The general limits above cover these routes too. A limit that several gateways share, and the check with real addresses on Testing, stay open in [#84](https://github.com/ISYS3462-Squad10HN/customer/issues/84).

## Event, favourite, membership and Inbox routes (#105, #281)

All routes using `IdentitySession` run Redis connection acquisition and subscription on a dedicated scheduler with four workers and up to 1,000 queued tasks per worker (4,000 total). The two-second revocation check includes queue time. A full queue, timeout or Redis failure returns 503 without forwarding the request. This limit applies only to the session check, so it does not cut off an established Inbox stream.

At restart, 100 signed Inbox reconnects should pass the session check when Redis is healthy. The filter regression queues the entire burst before the first connection is ready. The HTTP regression uses simulated Redis and local service endpoints to check public search and sign-in while all four workers are busy, followed by 503 during the outage, 200 on recovery and 401 for a revoked session.

For a cold-start rehearsal, have a local Redis stand-in accept connections without replying. Send 12 signed Event requests alongside public search and sign-in. Check that the protected requests return 503 without reaching Event, the unrelated requests finish while Redis is stalled and a fresh valid request succeeds after recovery. Keep the Identity signing key out of Event and Notification. Under [the agreed handoff](https://github.com/ISYS3462-Squad10HN/customer/pull/454#pullrequestreview-6572862238), Phong owns Identity and revocation, Vinh owns authenticated gateway forwarding, and Khôi owns the Event and Notification adapters. Keep routes and delivery disabled until that separate handoff and signed Testing are verified.

The gateway admits the pinned customer operations: Event catalogue, UUID detail, literal favourite list, PUT/DELETE favourite, Inbox GET and SSE GET, and membership GET. It verifies the bearer and revocation before dispatch; anonymous requests return 401, missing Identity configuration or an unavailable revocation store fails closed with 503. ADMIN and CUSTOMER can read the catalogue and detail. Only ADMIN can POST /api/events or PATCH and DELETE /api/events/{eventId} with a UUID. These routes use the same verified private Event hop. The gateway strips /api and forwards the method and payload once. Event independently enforces the role and its opt-in admin HTTP switch. Event and Notification receive verified customer, role, session, token and expiry claims with a separate private credential for each service. The gateway strips browser-supplied identity and private-hop headers on every route. It never forwards the browser bearer or refresh cookie on these two hops. Missing or shared hop credentials fail closed for the engagement routes. The services must independently establish the principal and recheck the stream session. This does not wire their adapters or enable delivery. The default profile forwards only membership read to Commerce using the verified customer and private hop credential; existing Commerce profiles retain their route. Provision the Identity read-only revocation ACL, key, network and Commerce credential through approved Testing configuration. Do not enable the Commerce payment profile just to provide membership. SSE preserves Last-Event-ID and upstream empty no-store 410, with a bounded initial response and no gateway retry.

The anonymous probe includes synthetic UUID detail. Passing 401 proves only ingress rejection. Keep application flags off and coordinate signed Testing via #229; signed-in Event/Inbox integration requires separately reviewed service principal, entitlement and eligibility/session adapters. Fixture transport tests are not actual service, partner or mailbox acceptance.

## Private engagement handoff

For Testing, provision distinct high-entropy `GATEWAY_EVENT_SECRET` and
`GATEWAY_NOTIFICATION_SECRET` values in the protected gateway environment
file referenced by `compose.testing-ingress.yml`. The production VM
configuration does not enable these hops. The receiving services require the matching secret, and
Notification requires its dedicated read-only Identity revocation account.
Never place these values in source, logs or browser configuration.

The Event adapter and Inbox session adapter are reviewed separately in #505.
Deploy matching signed service revisions and verify the private network and
revocation permissions before enabling the receiving adapters. An absent secret
returns 503 for an authenticated request. Roll back by disabling the receiving
adapters and removing the gateway credentials. Protected operations then fail
closed. The handoff alone does not activate suggestions or delivery.
