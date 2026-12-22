-- A crashed sender leaves a bounded lease. Only the current owner may finish it.
ALTER TABLE outbox ADD COLUMN mail_claim UUID;
ALTER TABLE outbox ADD COLUMN claimed_until TIMESTAMP WITH TIME ZONE;
