-- A singleton owner marker for this physical Commerce store. Never migrate by relabelling it.
CREATE TABLE IF NOT EXISTS commerce_database_identity (
  singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
  runtime_mode text NOT NULL CHECK(runtime_mode IN ('DEMO','COMMERCE')),
  processor_account text NOT NULL CHECK(processor_account <> '')
);

CREATE INDEX IF NOT EXISTS commerce_premium_capture_recovery
    ON commerce_payment (coalesce(reconcile_checked_at, capture_started_at), id)
    WHERE purpose='PREMIUM' AND status='REQUIRES_ACTION' AND capture_started_at IS NOT NULL
      AND NOT reconciliation_capture_seen AND reconciliation_capture_at IS NULL;
