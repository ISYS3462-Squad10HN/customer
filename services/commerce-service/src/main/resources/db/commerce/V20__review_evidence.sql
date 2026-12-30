-- The last hotel revision of each booking that the Reviews Service was told about.
-- V18 and V19 belong to the escrow and payout account changes.
ALTER TABLE commerce_booking ADD COLUMN IF NOT EXISTS evidence_revision bigint NOT NULL DEFAULT 0;

-- The first review date the hotel sent. Reviews gets it only when it matches the check-in date.
ALTER TABLE commerce_booking ADD COLUMN IF NOT EXISTS review_eligible_from date;

-- The hotel revision whose own message settled that date. A status reply has no date, so it settles nothing.
ALTER TABLE commerce_booking ADD COLUMN IF NOT EXISTS review_start_revision bigint;

CREATE INDEX IF NOT EXISTS commerce_booking_evidence_due
    ON commerce_booking (id) WHERE revision > evidence_revision;
