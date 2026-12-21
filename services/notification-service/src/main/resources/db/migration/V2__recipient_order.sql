-- Lock one durable row per recipient before allocating a delivery sequence.
-- Existing recipients are populated lazily on their next write.
CREATE TABLE notification_recipient_lock (
  recipient UUID PRIMARY KEY
);
