-- The Provider Portal knows an order by the ID sent with its first quote request.
ALTER TABLE commerce_quote ADD COLUMN IF NOT EXISTS order_id uuid;
UPDATE commerce_quote q SET order_id = coalesce(
    (SELECT b.id FROM commerce_booking b JOIN commerce_payment p ON p.id = b.payment_id
     WHERE b.quote_id = q.id AND p.status <> 'FAILED' LIMIT 1), q.id)
  WHERE order_id IS NULL;
ALTER TABLE commerce_quote ALTER COLUMN order_id SET DEFAULT gen_random_uuid();
ALTER TABLE commerce_quote ALTER COLUMN order_id SET NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS commerce_quote_order ON commerce_quote(order_id);

-- One outbox row is one logical message: every resend keeps its correlation ID.
ALTER TABLE commerce_outbox ADD COLUMN IF NOT EXISTS correlation_id uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE commerce_outbox ADD COLUMN IF NOT EXISTS provider_sends integer NOT NULL DEFAULT 0;
ALTER TABLE commerce_outbox ADD COLUMN IF NOT EXISTS provider_check_next boolean NOT NULL DEFAULT false;
ALTER TABLE commerce_outbox ADD COLUMN IF NOT EXISTS provider_due_at timestamptz;
ALTER TABLE commerce_outbox ADD COLUMN IF NOT EXISTS status_check_id uuid;
CREATE UNIQUE INDEX IF NOT EXISTS commerce_outbox_correlation ON commerce_outbox(correlation_id);
CREATE UNIQUE INDEX IF NOT EXISTS commerce_outbox_status_check ON commerce_outbox(status_check_id);

-- Partner IDs are opaque text on the wire. Anything that is not a plain UUID gets a local one here.
CREATE TABLE IF NOT EXISTS commerce_owner_reference (
  id uuid PRIMARY KEY,
  reference text NOT NULL UNIQUE
);
