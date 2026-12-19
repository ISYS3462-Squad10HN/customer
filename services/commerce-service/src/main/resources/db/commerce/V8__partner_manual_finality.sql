ALTER TABLE commerce_demo_partner
  ADD COLUMN IF NOT EXISTS manual_refund_completed boolean NOT NULL DEFAULT false;
