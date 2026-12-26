-- Supporting record, not a Figure 8 entity: the directory and shards are separate databases, so a new
-- phone number is claimed here before the shard is updated, and the old number is dropped after it.
-- This row marks the customer whose numbers are not settled yet. A newer change replaces it.
-- tried_at is the last time recovery took it, so that one it cannot settle goes behind the others.
CREATE TABLE phone_change (
    customer_id uuid PRIMARY KEY REFERENCES account_route (customer_id) ON DELETE CASCADE,
    change_id uuid NOT NULL,
    started_at timestamp with time zone NOT NULL,
    tried_at timestamp with time zone
);

CREATE INDEX phone_change_started ON phone_change (started_at);
