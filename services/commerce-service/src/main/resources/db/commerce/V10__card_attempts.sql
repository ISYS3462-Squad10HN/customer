-- Counts card-form attempts on a payment. The first shares the attempt's Stripe idempotency key;
-- a later one exists only after Stripe proved nothing was charged. Any attempt retires the simulator.
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS card_attempts integer NOT NULL DEFAULT 0;
