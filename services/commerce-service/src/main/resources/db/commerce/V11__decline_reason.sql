-- The contract reason for a refused booking payment, so an idempotent replay repeats the same
-- answer. Only contract values are stored; provider text is never kept here.
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS decline_reason text
  CHECK (decline_reason IN ('INSUFFICIENT_FUNDS','CARD_EXPIRED','INVALID_PAYMENT_DETAILS',
    'PAYMENT_METHOD_UNSUPPORTED','ISSUER_DECLINED','OTHER'));
