# identity-service

Customer identity and accounts bounded context: registration, authentication, sessions, and profiles (CP SRS §2.1–2.3).

- **Registration:** local accounts (CP-REG-S01…S04) with Medium validation rules (CP-REG-M01…M04); Ultimo SSO via one selected provider — Google, Microsoft, or Facebook (CP-REG-U01/U02).
- **Accounts sharding:** chosen and justified shard key; accounts saved in the correct shard (CP-REG-U03); login routed to the correct shard without broadcasting (CP-LOGIN-U03/U04); shard-key-changing profile edits migrate the complete account (CP-PROFILE-U02).
- **Sessions:** application JWE for local and SSO sessions containing provider-derived identity, application user ID and role (CP-LOGIN-U01); short-lived access tokens and longer-lived refresh tokens (CP-LOGIN-U02); lockout after five combined email/phone failures within 60 s (CP-LOGIN-M02); Redis-backed revocation checked during validation (CP-LOGIN-M03/M04).
- **Resilience:** circuit breaker on login destinations with controlled unavailability, distinguishing invalid credentials from service unavailability (CP-LOGIN-U06).
- **Data stores:** account shards (per-shard connection strings), Redis routing map (email/phone → shard) and revocation keys, avatar storage (CP-PROFILE-M01).
