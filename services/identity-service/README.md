# identity-service

Customer identity and accounts bounded context: registration, authentication, sessions, and profiles (CP SRS §2.1–2.3).

- **Registration:** local accounts (CP-REG-S01…S04) with Medium validation rules (CP-REG-M01…M04); Ultimo SSO via one selected provider — Google, Microsoft, or Facebook (CP-REG-U01/U02).
- **Accounts sharding:** chosen and justified shard key; accounts saved in the correct shard (CP-REG-U03); login routed to the correct shard without broadcasting (CP-LOGIN-U03/U04); shard-key-changing profile edits migrate the complete account (CP-PROFILE-U02).
- **Sessions:** application JWE for local and SSO sessions containing provider-derived identity, application user ID and role (CP-LOGIN-U01); short-lived access tokens and longer-lived refresh tokens (CP-LOGIN-U02); lockout after five combined email/phone failures within 60 s (CP-LOGIN-M02); Redis-backed revocation checked during validation (CP-LOGIN-M03/M04).
- **Resilience:** circuit breaker on login destinations with controlled unavailability, distinguishing invalid credentials from service unavailability (CP-LOGIN-U06).
- **Data stores:** account shards (per-shard connection strings), Redis routing map (email/phone → shard) and revocation keys, avatar storage (CP-PROFILE-M01).

## Local registration (#18)

`POST /auth/registrations` and `POST /auth/activations` follow the pinned browser contract. `POST /auth/activations/resend` follows [API #32](https://github.com/ISYS3462-Squad10HN/api-contract/pull/32), merged on 19 December 2026. They are off unless `roomscanner.identity.registration.enabled=true`. When enabled, supply from the deployment environment:

- `roomscanner.identity.directory.{url,username,password}`
- `roomscanner.identity.shards.a.*` and `roomscanner.identity.shards.b.*`, with the same three keys
- `roomscanner.identity.sealing-key`: base64 of 32 random bytes (passport numbers and pending activation tokens)

Apply `db/directory` to the directory database and `db/shard` to both shards, in version order (`V1`, `V2`, then `V3`), before enabling it. The entities follow the M1 report's Identity and Profile model. Two supporting tables are added because the directory and shards are separate databases:

- `registration_reservation` (directory) marks a route whose account is not confirmed yet.
- `registration_fence` (each shard) records whether a registration was `CREATED` or `ABANDONED`. The writer claims `CREATED` in the account's own transaction and recovery claims `ABANDONED`. The primary key lets only one win, and recovery waits for an open writer. A reservation is released only after `ABANDONED` wins. If the outcome cannot be read, the reservation stays until a later registration of the same identifier settles it.

`PostgresRegistrationTest` checks these guarantees on PostgreSQL. It runs when `IDENTITY_TEST_JDBC_URL`, `_USER` and `_PASSWORD` point at a disposable database, which CI provides, and is skipped otherwise.

A resend replaces the link of a pending account and queues one message in the same transaction. The previous link then returns 410. While a message with a usable link is queued, further requests do nothing. Delivery skips links that expired, were used or were replaced. The answer is 202 for every valid email; a shard outage is only logged, because reporting it would reveal that the account exists. Keep the feature off until the gateway rate limit for these routes and a delivery adapter are in place.

Identity sends activation and password reset links privately from the shard outbox. Keep both out of the shared Inbox and never run a second sender for the same flow. See [delivery ownership](../notification-service/Delivery-flows.md).

Apply `db/shard/V6__account_mail_claim.sql` to both account shards before starting the updated workers. V5 is reserved for Google SSO (#325). For a combined rollout, apply the SSO migration before V6. Immediate sends and scheduled retries acquire the same 120-second lease in a single conditional update. SMTP runs outside the transaction. Only the current claim may clear the sealed token on acceptance or release the message for retry on failure. A replacement worker can take over an expired lease after a crash.

Delivery attempts are **at least once** while a link is valid. A lost acknowledgement or a send that outlasts the lease may repeat the same one-time link. SMTP acceptance does not prove mailbox receipt.

Delivery is off by default. With registration enabled, configure `roomscanner.identity.mail.host`, `.port` (default 587), `.from` and `.portal-origin` (the trusted HTTPS portal origin without a path). Before enabling mail or upgrading an enabled sender, set `roomscanner.identity.mail.client-hostname` to the provisioned fully qualified DNS name of the sending client (for example, `mailer.example.test`). Identity requires this name for EHLO before and after STARTTLS. IP literals and single-label client names are rejected. The portal origin only controls links and may still use HTTPS on an IP or local host. Supply both `.username` and `.password` through deployment secrets if the relay requires authentication. Set `roomscanner.identity.mail.enabled=true` only for a verified relay with STARTTLS and a trusted server certificate. Disable it and restart to pause delivery. Pending links remain subject to expiry.

Before enabling browser recovery, verify the gateway and both routes with a seeded test mailbox. Activation opens `/activate` and recovery opens `/reset-password`, each with the token in the URL fragment. Check that a used link cannot be replayed. Never record the link or mailbox in evidence.

## Local sign-in (#77)

`POST /auth/sessions` follows `createLocalSession` in the pinned browser contract. It is off unless `roomscanner.identity.sign-in.enabled=true`. It also needs registration enabled (it uses the same directory and shards) and the Identity Redis (`spring.data.redis.*`; locally this is `redis-identity`). Supply from the deployment environment:

- `roomscanner.identity.session.access-key`: base64 of 32 random bytes, used to encrypt the access token

Behaviour:

- **Routing (CP-LOGIN-U03/U04).** The email or phone is looked up in Redis (`identity:route:<type>:<hmac>`; the HMAC key is derived from the access key, so a phone number cannot be guessed from Redis alone), then in the directory on a miss. Only that one shard is read. The account's own email or phone must match, so a route never signs anyone in. If Redis is down, sign-in uses the directory.
- **Lockout (CP-LOGIN-M02).** Five failed attempts within 60 seconds, counted per account across email and phone, lock the account for 15 minutes. A lock also refuses the right password, including a lock that starts while that password is being verified: one Redis script makes the final lock check and resets the failure count. It ends on its own after 15 minutes; a password reset ends it early. If Redis cannot be reached, sign-in answers 503 instead of skipping the lock.
- **Disclosure.** An unknown identifier and a wrong password both return 401 after the same password-hash work. 403 `ACCOUNT_NOT_ACTIVATED` is returned only after the right password.
- **Password reset (CP-LOGIN-M02 recovery, #19).** `POST /auth/password-resets` queues a link for an active local account and always answers the same 202; asking changes nothing, so a stranger cannot unlock an account or end its sessions. `POST /auth/password-resets/confirm` uses the link once within 1 hour. It sets the password, clears the lock and the failure count, ends every refresh session, revokes their access tokens and voids the account's other reset links. Redis is written before the database commits: if Redis is down the password does not change. A failed confirmation answers 503 with one of two codes. `PASSWORD_NOT_CHANGED` means the link was valid and the commit was never sent, so the old password and the link still stand. `SERVICE_UNAVAILABLE` covers everything else: the link could not be checked, the commit failed or its acknowledgement was lost, so nothing is promised. With either code, old sessions may already have ended and the lock may already be cleared; those Redis writes are not undone. A sign-in that verified the old password while the reset finished gets 401 and no session. Earlier links keep working until one is used, so repeated requests cannot break a link the customer already has. The relay sends the message, so it can take up to one `mail-retry-interval`, and delivery requires the private SMTP configuration above. The error codes are in api-contract #42.
- **Token (CP-LOGIN-M01).** The access token is a compact JWE (`alg: dir`, `enc: A256GCM`) that lasts 15 minutes. It carries the customer ID, role, email and a `jti`.
- **Circuit breaker (CP-LOGIN-U06, BE-U07).** The directory and each account shard have their own breaker. After three consecutive failures it opens for 10 seconds: sign-in for that shard answers 503 at once without calling it, and the other shard is not affected. One call then probes the destination, and its success resumes traffic. An unknown account or wrong password never counts as a failure. A connection attempt gives up after 3 seconds. PostgreSQL cancels a statement after 3 seconds, and a database that accepts the connection and then stops answering is cut off after 4, so a stalled query ends in 503 and cannot hold the probe. These limits cover every query of the service; a write cut off this way has an unknown outcome. Each Identity instance keeps its own state. Routing around an unhealthy Identity instance is the gateway's part and is still open (#95).

## Sessions (#82)

`POST /auth/tokens/refresh` (`refreshSession`) and `DELETE /auth/sessions/current` (`revokeCurrentSession`) are enabled together with sign-in and need no extra settings.

- **Refresh token.** Sign-in and refresh set the `rs_refresh` cookie (`Secure`, `HttpOnly`, `SameSite=Strict`, path `/api/auth`). The account shard stores only a SHA-256 hash, in `refresh_session`. A session ends 7 days after sign-in (`roomscanner.identity.session.refresh-ttl`), however often it is refreshed. An access token issued near that time expires with the session, and `expiresInSeconds` reports the shorter lifetime.
- **Rotation.** Each refresh replaces the token. Refreshes and sign-out for one account take turns on the account row, so a token has at most one successor. The system clock (UTC) is read after that wait, so a session that ended in the meantime is not refreshed.
- **Reuse.** A replaced token that comes back ends the whole session. In the first 10 seconds it only gets a 401, so two tabs refreshing together do not sign the customer out.
- **Sign-out and revocation (CP-LOGIN-M03/M04).** Every access token of a session carries the same `sid`. Sign-out revokes the refresh tokens, then writes `identity:revoked:<sid>` and `identity:revoked:<jti>` to the Identity Redis for slightly longer than an access token lives.
- **Outages.** If Redis, the directory or the shard does not answer, both endpoints return 503. A failed refresh does not use up the token unless the response itself is lost. A failed sign-out can be repeated.
- **Cross-site requests.** If the browser sends `Sec-Fetch-Site`, refresh accepts only `same-origin`.

**For the gateway (#19).** A protected route must decrypt the access token, check `exp`, then refuse it if either revocation key exists, and answer 503 if Redis cannot be reached. Until the gateway does this, a signed-out access token is refused only by sign-out itself and works elsewhere until it expires.

Not done yet: SSO sessions (#20), which will open a session through the same `SessionOpener`.

`RedisSignInStoresTest` checks routing, lockout and revocation on Redis. It runs when `IDENTITY_TEST_REDIS_HOST` and `_PORT` (and optionally `_PASSWORD`) point at a disposable instance, which CI provides, and is skipped otherwise.

## Profile (#102)

`GET /customers/me` and `PATCH /customers/me` (`getMyProfile`, `updateMyProfile`) are off unless `roomscanner.identity.profile.enabled=true`. They also need registration and sign-in enabled, and `db/directory/V2__phone_change.sql` applied to the directory. Every request needs the access token. An ended session gets 401, and 503 means that Redis could not confirm the session.

**Open contract question.** The contract requires `membership` in the answer. Commerce owns it and sends Identity nothing about it, so the field is left out instead of showing every customer as Standard. Keep the profile off until the contract settles where the portal reads membership; `GET /memberships/me` already has it.

Also wait for the gateway's limit for signed-in customers. A 409 tells whether a phone number is registered, so without that limit an account could be used to look up many numbers.

- **Fields (CP-PROFILE-S01, U01).** A merge patch changes only the fields it names, with the registration rules. `passportNumber: null` clears the passport number; `null` is invalid for any other field. Email, password and unknown fields get 400, for local and SSO accounts alike. One invalid field refuses the whole edit.
- **Saving.** An edit is saved in the account's shard before the answer, and only if the account did not change after it was read. Otherwise it is applied again to the newer account, so edits of different fields at the same moment are all kept.
- **New phone number.** The directory and the shards are separate databases, so the number is claimed in the directory first (409 `PHONE_TAKEN` if another account has it), then saved in the shard, and then the old number is released. Sign-in compares the number with the shard, so only the saved number signs in at any point. `phone_change` in the directory marks a change that is not finished. Every minute a job settles the ones older than 2 minutes, with the shard's number as the truth.
- **Country of residence.** A country on the other shard gets 400 until accounts can move (#97).
- **Avatar (CP-PROFILE-M01).** Not built yet.

`PostgresProfileTest` checks simultaneous edits on PostgreSQL, under the same conditions as `PostgresRegistrationTest`.
