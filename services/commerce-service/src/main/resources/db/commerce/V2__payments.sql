ALTER TABLE commerce_booking ADD COLUMN IF NOT EXISTS before_cancel text;

CREATE TABLE IF NOT EXISTS commerce_payment (
    id uuid PRIMARY KEY,
    customer_id uuid NOT NULL,
    booking_id uuid UNIQUE REFERENCES commerce_booking(id),
    purpose text NOT NULL CHECK (purpose IN ('BOOKING','PREMIUM')),
    currency text NOT NULL CHECK (currency IN ('USD','KRW')),
    amount_minor bigint NOT NULL CHECK (amount_minor >= 0),
    status text NOT NULL CHECK (status IN ('PROCESSING','REQUIRES_ACTION','CAPTURED','FAILED','RELEASED','REFUND_PENDING','REFUND_FAILED','REFUNDED')),
    processor_account text,
    provider_reference text,
    capture_started_at timestamptz,
    captured_at timestamptz,
    released_at timestamptz,
    refunded_at timestamptz,
    valid_until timestamptz,
    expired_at timestamptz,
    CHECK ((purpose = 'BOOKING') = (booking_id IS NOT NULL)),
    CHECK (purpose <> 'PREMIUM' OR (currency = 'USD' AND amount_minor = 10000)),
    UNIQUE (processor_account, provider_reference)
);

CREATE UNIQUE INDEX IF NOT EXISTS one_premium_purchase
    ON commerce_payment(customer_id) WHERE purpose = 'PREMIUM'
    AND status IN ('REQUIRES_ACTION','PROCESSING','CAPTURED') AND expired_at IS NULL;

CREATE TABLE IF NOT EXISTS commerce_settlement (
    action_id uuid NOT NULL,
    operation text NOT NULL CHECK (operation IN ('RELEASE','REFUND','REVERSAL')),
    payment_id uuid NOT NULL REFERENCES commerce_payment(id),
    original_reference text NOT NULL,
    status text NOT NULL DEFAULT 'READY' CHECK (status IN ('READY','PENDING','SUCCEEDED','FAILED')),
    result_reference text,
    revision bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (action_id, operation),
    UNIQUE (payment_id, operation)
);
CREATE INDEX IF NOT EXISTS settlement_queue ON commerce_settlement(status) WHERE status = 'READY';
