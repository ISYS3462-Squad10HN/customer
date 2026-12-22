-- Do not backfill old fixtures with the time Commerce happened to observe them.
ALTER TABLE commerce_demo_processor ADD COLUMN IF NOT EXISTS captured_at timestamptz;
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS reconciliation_capture_at timestamptz;
ALTER TABLE commerce_payment ADD COLUMN IF NOT EXISTS reconciliation_capture_seen boolean NOT NULL DEFAULT false;
