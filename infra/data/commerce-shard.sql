SET ROLE identity;
BEGIN;
SELECT to_regclass('customer_account') IS NULL AS fresh,
       to_regclass('refresh_session') IS NULL AS needs_sessions \gset
\if :fresh
    \i /identity/shard/V1__customer_account.sql
    \i /identity/shard/V2__registration_fence.sql
    \i /identity/shard/V3__outbox_token.sql
\endif
\if :needs_sessions
    \i /identity/shard/V4__refresh_session.sql
\endif
COMMIT;
