-- pending_since is set once. checked_at moves on every lookup, so it cannot measure age.
ALTER TABLE commerce_settlement ADD COLUMN IF NOT EXISTS pending_since timestamptz;
ALTER TABLE commerce_settlement ADD COLUMN IF NOT EXISTS flagged_at timestamptz;

-- The real age of refunds already waiting is unknown, so their 24 hours start now.
UPDATE commerce_settlement SET pending_since=now() WHERE status='PENDING' AND pending_since IS NULL;
