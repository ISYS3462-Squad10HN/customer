-- Only for the local Commerce demo. Keep the existing Identity database as its directory.
\set ON_ERROR_STOP on
SELECT format('CREATE DATABASE %I OWNER identity', shard)
FROM (VALUES ('identity_a'), ('identity_b')) AS shards(shard)
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = shard)
\gexec
REVOKE CONNECT ON DATABASE identity_a, identity_b FROM PUBLIC;

\connect identity
SET ROLE identity;
BEGIN;
SELECT to_regclass('account_route') IS NULL AS fresh,
       to_regclass('phone_change') IS NULL AS needs_phone_changes,
       to_regclass('migration_journal') IS NULL AS needs_moves \gset
\if :fresh
    \i /identity/directory/V1__account_directory.sql
\endif
\if :needs_phone_changes
    \i /identity/directory/V2__phone_change.sql
\endif
\if :needs_moves
    \i /identity/directory/V3__migration_journal.sql
\endif
COMMIT;

\connect identity_a
\ir /shard.sql
\connect identity_b
\ir /shard.sql
