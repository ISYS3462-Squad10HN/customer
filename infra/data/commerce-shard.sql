SET ROLE identity;
BEGIN;
SELECT to_regclass('customer_account') IS NULL AS fresh,
       to_regclass('refresh_session') IS NULL AS needs_sessions,
       to_regclass('sso_identity') IS NULL AS needs_sso,
       NOT EXISTS (SELECT FROM pg_attribute
                   WHERE attrelid = to_regclass('outbox') AND attname = 'mail_claim')
         AS needs_mail_claim,
       to_regclass('account_move_fence') IS NULL AS needs_moves,
       to_regclass('avatar') IS NULL AS needs_avatar \gset
\if :fresh
    \i /identity/shard/V1__customer_account.sql
    \i /identity/shard/V2__registration_fence.sql
    \i /identity/shard/V3__outbox_token.sql
\endif
\if :needs_sessions
    \i /identity/shard/V4__refresh_session.sql
\endif
\if :needs_sso
    \i /identity/shard/V5__sso_identity.sql
\endif
\if :needs_mail_claim
    \i /identity/shard/V6__account_mail_claim.sql
\endif
\if :needs_moves
    \i /identity/shard/V7__account_move.sql
\endif
\if :needs_avatar
    \i /identity/shard/V8__avatar.sql
\endif
COMMIT;
