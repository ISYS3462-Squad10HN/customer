-- Keep immutable request data even when a later favourite replaces the current job.
CREATE TABLE regional_event_exchange (
    correlation_id uuid PRIMARY KEY,
    request_body text NOT NULL,
    retry_at timestamp with time zone NOT NULL,
    request_attempt integer NOT NULL DEFAULT 1,
    request_budget integer NOT NULL DEFAULT 4,
    received_body text,
    reply_attempt integer NOT NULL DEFAULT 0,
    reply_budget integer NOT NULL DEFAULT 4,
    reply_retry_at timestamp with time zone,
    delivery_budget integer NOT NULL DEFAULT 4,
    completed_at timestamp with time zone,
    recipient_id uuid,
    delivery_body text,
    delivery_attempt integer NOT NULL DEFAULT 0,
    delivery_state varchar(12) CHECK (delivery_state IN ('PENDING','ACCEPTED','SUPPRESSED','BLOCKED')),
    CHECK ((delivery_state IS NULL) = (delivery_body IS NULL)),
    CHECK ((recipient_id IS NULL) = (delivery_body IS NULL)),
    CHECK (delivery_body IS NULL OR completed_at IS NOT NULL)
);

CREATE INDEX regional_event_exchange_pending
    ON regional_event_exchange (completed_at, retry_at);

CREATE INDEX regional_event_exchange_delivery
    ON regional_event_exchange (delivery_state, retry_at);

-- Exhausted leases stay queryable. Recovery extends one budget, never resets a fencing counter.
CREATE VIEW regional_event_exchange_failures AS
SELECT x.correlation_id,
  CASE WHEN x.delivery_state='BLOCKED' THEN 'INCOMPATIBLE'
       WHEN x.delivery_state='PENDING' THEN 'DELIVERY'
       WHEN j.status='SENT' AND x.received_body IS NOT NULL THEN 'ELIGIBILITY'
       ELSE 'REQUEST' END AS phase
FROM regional_event_exchange x
LEFT JOIN regional_event_suggestion_job j ON j.correlation_id=x.correlation_id
WHERE x.delivery_state='BLOCKED'
   OR (x.delivery_state='PENDING' AND x.delivery_attempt>=x.delivery_budget AND x.retry_at<=CURRENT_TIMESTAMP)
   OR (x.completed_at IS NULL AND j.status IN ('SCHEDULED','SENT') AND
      ((j.status='SENT' AND x.received_body IS NOT NULL AND x.reply_attempt>=x.reply_budget AND x.reply_retry_at<=CURRENT_TIMESTAMP)
      OR ((x.received_body IS NULL OR j.status='SCHEDULED') AND x.request_attempt>=x.request_budget AND x.retry_at<=CURRENT_TIMESTAMP)));
