ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS reconcile_checked_at timestamptz;
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS expired_unsent boolean NOT NULL DEFAULT false;

CREATE INDEX IF NOT EXISTS commerce_capture_recovery
    ON commerce_payment (coalesce(reconcile_checked_at, capture_started_at), id)
    WHERE purpose='BOOKING' AND status='PROCESSING' AND capture_started_at IS NOT NULL
      AND reconciliation_capture_at IS NULL;
