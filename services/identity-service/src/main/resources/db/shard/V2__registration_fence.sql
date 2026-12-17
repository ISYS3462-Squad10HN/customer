-- Registration fence (#191 review). The directory and the shard are separate databases, so the
-- shard alone decides whether a registration attempt exists. The writer claims CREATED in the same
-- transaction as the account; recovery claims ABANDONED. The primary key lets exactly one claim
-- win, and a concurrent claim waits until the first commits or rolls back. A reservation is
-- released only after ABANDONED wins, when the account can no longer be created.
CREATE TABLE registration_fence (
    customer_id uuid PRIMARY KEY,
    outcome varchar(9) NOT NULL CHECK (outcome IN ('CREATED', 'ABANDONED')),
    decided_at timestamp with time zone NOT NULL
);

-- Accounts created before this migration were written by a writer that has finished.
INSERT INTO registration_fence (customer_id, outcome, decided_at)
SELECT customer_id, 'CREATED', created_at FROM customer_account;
