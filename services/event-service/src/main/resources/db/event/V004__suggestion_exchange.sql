-- Keep immutable request data even when a later favourite replaces the current job.
CREATE TABLE regional_event_exchange (
    correlation_id uuid PRIMARY KEY,
    request_body text NOT NULL,
    retry_at timestamp with time zone NOT NULL,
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
