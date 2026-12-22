-- A due time is not evidence of broker publication. Never backfill it as sent time.
ALTER TABLE regional_event_suggestion_job ADD COLUMN published_at timestamp with time zone;
ALTER TABLE regional_event_suggestion_job ADD CONSTRAINT publication_has_correlation
    CHECK (published_at IS NULL OR (correlation_id IS NOT NULL AND status IN ('SENT', 'CANCELLED')));
