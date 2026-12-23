#!/bin/sh
# Disposable PostgreSQL logical-backup proof for the Commerce cutover; no external database.
set -eu
unset PGSERVICE PGSERVICEFILE PGDATABASE PGUSER PGPASSWORD PGPASSFILE PGHOSTADDR PGOPTIONS
tmp=$(mktemp -d)
mkdir "$tmp/socket"
export PGHOST="$tmp/socket" PGPORT=5432 PGUSER=postgres
trap 'pg_ctl -D "$tmp/data" -m fast -w stop >/dev/null 2>&1 || true' EXIT
initdb -D "$tmp/data" -U postgres --auth-local=trust --auth-host=reject >/dev/null
pg_ctl -D "$tmp/data" -o "-k $tmp/socket -c listen_addresses=''" -w start >/dev/null
createdb commerce_cutover_source
createdb commerce_cutover_restore
for migration in /src/services/commerce-service/src/main/resources/db/commerce/V[0-9]__*.sql /src/services/commerce-service/src/main/resources/db/commerce/V[0-9][0-9]__*.sql; do
  psql -X -v ON_ERROR_STOP=1 -d commerce_cutover_source -f "$migration" >/dev/null 2>&1
done
psql -X -v ON_ERROR_STOP=1 -d commerce_cutover_source >/dev/null <<'SQL'
INSERT INTO commerce_database_identity(singleton,runtime_mode,processor_account)
VALUES (true,'COMMERCE','acct_synthetic_only');
INSERT INTO commerce_payment(id,customer_id,purpose,currency,amount_minor,status,processor_account,provider_reference,capture_started_at,captured_at,valid_until)
VALUES ('00000000-0000-4000-8000-000000000001','00000000-0000-4000-8000-000000000011','PREMIUM','USD',10000,'CAPTURED','acct_synthetic_only','pi_synthetic_captured','2026-01-01','2026-01-01','2027-01-01'),
       ('00000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000012','PREMIUM','USD',10000,'REQUIRES_ACTION','acct_synthetic_only','pi_synthetic_held','2026-01-01',NULL,NULL);
INSERT INTO commerce_inbox(source,event_id) VALUES ('stripe','evt_synthetic_captured');
INSERT INTO commerce_outbox(kind,aggregate_id,dedup_key,payload)
VALUES ('MEMBERSHIP_ACTIVATED','00000000-0000-4000-8000-000000000011','synthetic-only','{}');
SQL
# Compare every Commerce table, including stable synthetic row contents, not merely row counts.
# Neither row values nor per-table row hashes leave the disposable container.
fingerprint() {
  psql -X -At -v ON_ERROR_STOP=1 -d "$1" <<'SQL'
SELECT format('SELECT %L, count(*), md5(coalesce(string_agg(to_jsonb(t)::text, chr(10) ORDER BY to_jsonb(t)::text),'''')) FROM %I.%I t;',tablename,schemaname,tablename)
FROM pg_tables WHERE schemaname='public' AND left(tablename,9)='commerce_' ORDER BY tablename
\gexec
SQL
}
fingerprint commerce_cutover_source > "$tmp/source.txt"
pg_dump -Fc --dbname=commerce_cutover_source --file="$tmp/commerce.dump"
pg_restore --exit-on-error --single-transaction --dbname=commerce_cutover_restore "$tmp/commerce.dump" >/dev/null
fingerprint commerce_cutover_source > "$tmp/source-after.txt"
cmp "$tmp/source.txt" "$tmp/source-after.txt"
fingerprint commerce_cutover_restore > "$tmp/restored.txt"
cmp "$tmp/source.txt" "$tmp/restored.txt"
psql -X -At -v ON_ERROR_STOP=1 -d commerce_cutover_restore <<'SQL'
SELECT 'restored_payment_rows=' || count(*) FROM commerce_payment;
SELECT 'restored_captured_entitlements=' || count(*) FROM commerce_payment WHERE purpose='PREMIUM' AND status='CAPTURED' AND valid_until IS NOT NULL;
SELECT 'restored_started_unresolved=' || count(*) FROM commerce_payment WHERE status='REQUIRES_ACTION' AND capture_started_at IS NOT NULL;
SELECT 'restored_inbox_rows=' || count(*) FROM commerce_inbox;
SELECT 'restored_outbox_rows=' || count(*) FROM commerce_outbox;
SELECT 'restored_commerce_tables=' || count(*) FROM pg_tables WHERE schemaname='public' AND left(tablename,9)='commerce_';
SQL
printf 'archive_sha256='
sha256sum "$tmp/commerce.dump" | cut -d' ' -f1
echo 'PASS: logical backup restored with exact synthetic row content and counts; original unchanged.'
