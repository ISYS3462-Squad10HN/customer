-- Records how a person resolved an unknown payout account creation, and lets the provider go on.
-- When to use which outcome: verification/commerce-provider-kafka.md, "Resolve an unknown creation".
-- psql -v provider=... -v attempt=... -v outcome=NOT_CREATED -v closed_by=... -v checked_by=... \
--   -v evidence=... -f close-payout-attempt.sql
-- "INSERT 0 1" means closed. "INSERT 0 0" means nothing matched, so nothing changed.
WITH closed AS (
  DELETE FROM commerce_payout_setup
  WHERE provider_id = CAST(:'provider' AS uuid)
    AND attempt = CAST(:'attempt' AS uuid)
    AND started_at <= now() - interval '7 days'
    AND (:'outcome' = 'LINKED') = EXISTS (
      SELECT 1 FROM commerce_hotel_account a WHERE a.provider_id = commerce_payout_setup.provider_id)
  RETURNING attempt, provider_id, started_at
)
INSERT INTO commerce_payout_setup_closed
  (attempt, provider_id, started_at, outcome, closed_by, checked_by, evidence)
SELECT attempt, provider_id, started_at, :'outcome', :'closed_by', :'checked_by', :'evidence'
FROM closed;
