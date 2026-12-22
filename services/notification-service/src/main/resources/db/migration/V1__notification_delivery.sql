-- Stable producer intent IDs are scoped to one recipient. The row is also
-- the email outbox. No email address, password or activation token is stored.
CREATE TABLE notification_delivery (
  seq BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  notification_id UUID NOT NULL UNIQUE,
  recipient UUID NOT NULL,
  intent_id UUID NOT NULL,
  kind VARCHAR(40) NOT NULL,
  payload TEXT NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  in_inbox BOOLEAN NOT NULL,
  is_read BOOLEAN NOT NULL DEFAULT FALSE,
  mail_state VARCHAR(20) NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  retry_at TIMESTAMP WITH TIME ZONE,
  UNIQUE (recipient, intent_id)
);
CREATE INDEX notification_inbox ON notification_delivery (recipient, in_inbox, seq);
CREATE INDEX notification_retry ON notification_delivery (mail_state, retry_at);
