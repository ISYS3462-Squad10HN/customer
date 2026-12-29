-- Before escrow, a Stripe release was saved as pending without asking Stripe, so it can still be sent.
-- This script runs at every start. The missing column proves that escrow has never run here.
UPDATE commerce_settlement s SET status='READY',pending_since=NULL,flagged_at=NULL
FROM commerce_payment p
WHERE p.id=s.payment_id AND p.status='CAPTURED' AND s.operation='RELEASE' AND s.status='PENDING'
  AND NOT EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema=current_schema() AND table_name='commerce_payment' AND column_name='paid_out_at');

-- A hold and a bank payout are recorded beside the status, so older readers keep working.
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS authorized_at timestamptz;
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS paid_out_at timestamptz;

-- The Stripe connected account that receives each hotel's money. An operator adds these rows.
CREATE TABLE IF NOT EXISTS commerce_hotel_account (
    provider_id uuid PRIMARY KEY,
    connected_account text NOT NULL CHECK (connected_account ~ '^acct_[A-Za-z0-9]+$')
);

ALTER TABLE commerce_settlement
    DROP CONSTRAINT IF EXISTS commerce_settlement_operation_check,
    ADD CONSTRAINT commerce_settlement_operation_check
        CHECK (operation IN ('RELEASE','REFUND','REVERSAL','PAYOUT'));

CREATE INDEX IF NOT EXISTS settlement_pending_check
    ON commerce_settlement (checked_at NULLS FIRST, action_id)
    WHERE status='PENDING';
