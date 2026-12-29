-- Moves of an account to the other shard (#97). Apply to shard A and shard B.
-- Set while the account moves away. It is frozen then: the move has already read it, so a change saved
-- here would be lost. It can still be read until it is gone.
ALTER TABLE customer_account ADD COLUMN migration_id uuid;

-- The same kind of fence as registration_fence, for the copy in the new shard. A move writes COPIED in
-- the transaction of the copy, and giving up on it writes ABANDONED. Only one of them can come first,
-- so a slow request cannot leave a copy behind after its move was undone.
CREATE TABLE account_move_fence (
    migration_id uuid PRIMARY KEY,
    outcome varchar(9) NOT NULL CHECK (outcome IN ('COPIED', 'ABANDONED')),
    decided_at timestamp with time zone NOT NULL
);
