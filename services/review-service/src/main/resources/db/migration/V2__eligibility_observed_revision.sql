-- Apply after V1 with all eligibility writers stopped. Never rewrite V1.
BEGIN;
SET LOCAL lock_timeout = '3s';
ALTER TABLE review_eligibility ADD COLUMN highest_observed_revision bigint;
-- V1 did not retain the revision of a quarantined higher snapshot. Do not
-- guess that counter or silently clear the conflict during an upgrade.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM review_eligibility WHERE conflicting_revision) THEN
        RAISE EXCEPTION 'Reconcile conflicting eligibility from authoritative history before V2'
            USING ERRCODE = '23514';
    END IF;
END;
$$;
UPDATE review_eligibility SET highest_observed_revision = reservation_revision;
ALTER TABLE review_eligibility
    ALTER COLUMN highest_observed_revision SET NOT NULL,
    ADD CONSTRAINT review_eligibility_observed_revision CHECK (
        highest_observed_revision >= reservation_revision AND
        (conflicting_revision OR highest_observed_revision = reservation_revision)
    );
COMMIT;
