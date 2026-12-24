ALTER TABLE commerce_settlement ADD COLUMN IF NOT EXISTS checked_at timestamptz;

CREATE INDEX IF NOT EXISTS commerce_refund_checks
    ON commerce_settlement (checked_at NULLS FIRST, action_id)
    WHERE operation='REFUND' AND status='PENDING';
