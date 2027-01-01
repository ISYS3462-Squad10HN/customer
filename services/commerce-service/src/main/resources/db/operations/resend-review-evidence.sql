-- Run on the Commerce database before Reviews rebuilds from the booking topic.
-- Commerce then sends the current state of every booking again. See Reviews' FOUNDATION.md.
UPDATE commerce_booking SET evidence_revision = 0 WHERE evidence_revision > 0;
