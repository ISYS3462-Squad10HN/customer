# Commerce database identity cutover and rollback

Related acceptance: [#90](https://github.com/ISYS3462-Squad10HN/customer/issues/90), [#96](https://github.com/ISYS3462-Squad10HN/customer/issues/96), [#229](https://github.com/ISYS3462-Squad10HN/customer/issues/229). See the [Commerce profile and drain rules](../services/commerce-service/CONTEXT.md#stop-new-payments-without-disabling-recovery) and [Provider transport procedure](commerce-provider-kafka.md#switch-it-on).

**Hold the rollout.** This is a plan for the owner's review, not a claim about any current database, account, or live acceptance. The application intentionally refuses a nonempty unmarked store and rejects a different runtime or processor account before it serves requests. The existing runtime may still be the only handler for a delayed payment. The hold covers switching on `commerce` or `commerce-demo`, and deploying this version anywhere either one already runs. Neither a merge nor green CI is permission for that: the owner and an independent reviewer approve each environment first. An environment that runs Commerce with `local` only does not run these migrations or the identity check, so an update there is not held. Read the active profile in the Commerce startup log before relying on this. Do not change a profile, database, account, Provider transport, or callback route merely to get past the guard.

## 1. Owner preflight (read-only)

The owner checks the current deployment manifest and controller's active revision privately on each instance. Confirm the selected profile and Provider transport, that its database and processor identity actually match the intended environment, and that callbacks, gateway, settlement/reconciliation jobs and outbound event processing still reach that original runtime. Record only pass/fail, counts, timestamps and the reviewed revision. Do not print DSNs, account IDs, keys, customer/payment IDs, event bodies, or service logs. If the current identity or routes cannot be verified, stop.

In an owner-approved read-only `psql` database session for that exact Commerce store, use a consistent snapshot. The statements below output counts (and whether the marker exists); no identifiers, transaction amounts or payloads. The table-count query dynamically checks the Commerce tables present on the old schema.

```sql
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT to_regclass('commerce_database_identity') IS NOT NULL AS marker_exists;
SELECT format('SELECT %L AS category, count(*) AS rows FROM %I.%I;',
              tablename,schemaname,tablename)
FROM pg_tables WHERE schemaname=current_schema() AND left(tablename,9)='commerce_'
ORDER BY tablename
\gexec

SELECT status, count(*) FROM commerce_payment GROUP BY status ORDER BY status;
SELECT count(*) AS active_memberships FROM commerce_payment
WHERE purpose='PREMIUM' AND status='CAPTURED' AND expired_at IS NULL AND valid_until>now();
SELECT count(*) AS started_unresolved FROM commerce_payment
WHERE status IN ('PROCESSING','REQUIRES_ACTION') AND capture_started_at IS NOT NULL;
SELECT count(*) AS missing_processor_provenance FROM commerce_payment
WHERE processor_account IS NULL AND
 (capture_started_at IS NOT NULL OR provider_reference IS NOT NULL OR captured_at IS NOT NULL
   OR status IN ('CAPTURED','RELEASED','REFUND_PENDING','REFUND_FAILED','REFUNDED'));
SELECT count(DISTINCT processor_account) AS distinct_recorded_accounts FROM commerce_payment
WHERE processor_account IS NOT NULL;
SELECT status, count(*) FROM commerce_booking GROUP BY status ORDER BY status;
SELECT status, count(*) FROM commerce_settlement GROUP BY status ORDER BY status;
SELECT count(*) AS unpublished_outbox FROM commerce_outbox WHERE published_at IS NULL;
ROLLBACK;
```

If the marker exists, run the following in a new read-only consistent snapshot. Compare the stored mode/account to the deployment privately; output only whether it matches. These counts do not attest that the processor really captured money.

```sql
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT count(*) AS binding_rows FROM commerce_database_identity;
SELECT count(*) AS mismatched_payment_accounts
FROM commerce_payment p CROSS JOIN commerce_database_identity b
WHERE p.processor_account IS NOT NULL AND p.processor_account<>b.processor_account;
ROLLBACK;
```

If the Provider exchange columns are present (V14+), inventory the dispatch schedule separately:

~~~sql
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT kind, count(*) AS rows,
       count(*) FILTER (WHERE published_at IS NULL) AS unpublished,
       count(*) FILTER (WHERE provider_due_at IS NOT NULL) AS scheduled,
       count(*) FILTER (WHERE provider_check_next) AS awaiting_status
FROM commerce_outbox GROUP BY kind ORDER BY kind;
ROLLBACK;
~~~

If a column/table is absent, classify that schema as legacy; do not fill the gap by changing it. Review unresolved payment/booking states, real owner replies, refunds, outbox and Provider acknowledgements (including pending settlement, status-only reconciliation, unacknowledged commands, DLQ and linked contracts). A zero count alone does not prove an external payment or provider event is final. Never infer entitlement, account ownership or no outstanding work from the marker alone. A missing or nonmatching marker, incompatible provenance, or any unexplained record is a stop condition, not an invitation to create a marker.

## 2. Freeze new checkout, preserve the source

1. Keep the original profile, database, processor account, callback secret/ingress, gateway, Provider transport, workers, inbox/outbox and recovery handlers online. Identify who owns each outstanding dependency. No profile or processor switch while obligations remain.
2. On a runtime that already supports it, set `COMMERCE_CHECKOUT_ENABLED=false` on every instance and gracefully replace them, retaining the original store and account. On a **legacy** runtime, the variable alone may do nothing. Instead, the owner must review the existing gateway/ingress admission rules to reject new quote/booking/Premium checkout and new card/demo capture writes: POST `/booking-quotes`, `/bookings`, `/memberships/premium/checkout`, `/payments/{id}/card`, and any `/demo/` payment-admission paths. Retain GET `/memberships/me`, `/bookings`, `/bookings/{id}`, `/payments/{id}`, `/payments/{id}/next-action`, POST `/payments/{id}/verify`, `/bookings/{id}/cancellation-requests`, and `/webhooks/payments/stripe`; preserve necessary Provider and settlement traffic. If a legacy route cannot distinguish a new capture from a retry, temporarily refuse the write and retain status/verification, signed webhooks, existing challenge retrieval and settlement/cancellation recovery. Verify refusal and continued recovery on an approved disposable copy before changing live routing. If safe admission cannot be established without blocking unresolved obligations, stop and keep the original deployment.
3. Confirm every instance has stopped admitting new payments (not just UI controls). Continue signed callbacks, owner read/status, processor lookup, reconciliation, refunds/settlement and outbox until obligations are verified. Do not retry a charge because a reply was lost. Record remaining started attempts, active entitlements, booking/settlement/reversal/outbox and unfinished Provider activity. A timeout, idle queue or missing reply is not completion. Keep original callback/recovery handlers even after apparently settling until the owner confirms retry/retention obligations.

## 3. Backup and decision gate

Make a consistent **logical backup** of the original database, with its schema, rows, sequences, constraints and privileges. Use the owner's private existing PostgreSQL connection profiles, a restricted encrypted backup location, and compatible client/server versions. Never paste credentials or account details into the runbook or logs. Example owner-operated commands, after separate approval and preprovisioning an **empty, isolated** restore database with the required roles/extensions:

```sh
umask 077
# Keep a REPEATABLE READ READ ONLY transaction open in a private source session.
# Run SELECT pg_export_snapshot(); and only the SELECT/count statements above in that same session (no ROLLBACK until the dump finishes).
# Supply its temporary snapshot handle privately to the dump; do not publish it.
pg_dump --dbname='service=approved-commerce-source' --snapshot="$SNAPSHOT"   --format=custom --file="$PRIVATE_BACKUP"
sha256sum "$PRIVATE_BACKUP"
# Restore only into the dedicated empty offline restore target, never the original.
pg_restore --dbname='service=approved-empty-isolated-restore' --exit-on-error   --single-transaction "$PRIVATE_BACKUP"
```

Close the snapshot transaction after the dump. Verify restore counts against the snapshot (not the later mutable source), schema/constraints, ownership and permissions, sequences, payment and processor references, capture history, entitlements, settlements, inbox/outbox, idempotency and Provider dispatch history privately; retain only counts/hash/timestamps and pass/fail in the evidence. Keep original handler running if restore fails; do not switch. A backup is not authoritative after further source events. Never restore over an active source or roll back to an older snapshot after any callback/payment changes without reviewed reconciliation of every intervening event.

Choose explicitly:

- **Existing marked and exactly compatible store:** continue only if provenance, obligations and restore are verified. Drain is admission-only; retain the same database, account and callback route.
- **Legacy nonempty or incompatible store:** there is no automatic migration in this PR. Keep old runtime and store authoritative. Either (a) obtain independently reviewed, tested data migration design that preserves all obligations and authentic source provenance, including old callback/replay coverage, without relabeling, deleting or converting payments, or (b) provision a clean, isolated store for the new mode. For (b), the new store starts closed with no legacy entitlements, and must not receive old customer/payment callbacks or become the active service while the old store has obligations or active memberships unless an explicitly reviewed split-route/continuity design exists. Do not sacrifice existing entitlements for a clean startup.
- **Failed or missing evidence:** no cutover. Do not manually insert, erase, or relabel the legacy identity marker. Do not use a fixture processor for a real-account payment. An independently approved migration and real deployment acceptance remain separate work.

## 4. Candidate and rollback

Boot the candidate against **only** its approved store, with admission closed, and require verified startup/marker, zero unexpected records, signed callback authentication and read ownership/reconciliation tests. Inspect counts from the original separately; do not route live traffic to both copies of the same payments. Verify one held signed event before/after restart, duplicate webhook delivery, one entitlement/outbox record, and no duplicate capture in a disposable replay. Verify Provider transport separately without enabling it here.

If startup, provenance, backup, webhook, recovery, entitlement or routing checks fail, stop the candidate; leave or return traffic and callbacks to the original runtime and authoritative database in drain mode. Never enable parallel recovery on a restored copy of the same live payment obligations. If the candidate ever admitted a payment, preserve its database and handler too and reconcile both before choosing routing; do not overwrite either store or silently retry. Reopen admission only after explicit owner and independent review of all the evidence, including live acceptance in the target environment. This procedure does not enable a deployment timer or authorize a release.

## Disposable rehearsal (review evidence, not live acceptance)

Run in a network-isolated container with only public cached Maven dependencies, Java 25, and the repository checkout. No real Stripe or Provider account or broker is used:

```sh
mvn -pl services/commerce-service -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CommerceModeIsolationTest test
```

The added `cutoverKeepsOriginalRecoveryAndVerifiesDisposableBackupRestore` test uses embedded PostgreSQL, a synthetic processor and local HTTP. It verifies a same-cluster database-copy backup and restore, marks no existing store, rejects marked-mismatch and synthetic legacy copies before serving, starts a clean closed candidate, aborts while the original remains available, and delivers the held signed event to the original twice. Counts and callback/entitlement outcomes are checked; a restored copy never receives the original payment callbacks. The legacy clone is synthesized from fixture data in this test only. The original runtime in this fixture is the current binary with the original account; it is not proof of the actual legacy binary or live gateway routes.

For a separate actual PostgreSQL custom-format logical backup/restore using only disposable synthetic rows, use the already available PostgreSQL 14 container image (no mounted database data and no network):

```sh
docker run --rm --network none --user postgres \
  -v "${PWD}:/src:ro" --entrypoint sh postgres:14-alpine /src/verification/commerce-cutover-backup.sh
```

The script creates its own socket and database cluster, dumps and restores the synthetic Commerce store, compares all table contents and prints only aggregate counts and archive hash. It never uses the owner's source connection. A same-cluster fixture restore and this synthetic logical backup prove mechanics, not live recovery, actual Stripe account provenance, or authorization to apply any changes. Hosted CI, independent review and owner-controlled Testing acceptance remain separate.
