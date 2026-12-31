-- Moves of an account to the other shard (#97). Apply to shard A and shard B.
-- Set while the account moves, in both shards. It is frozen then. In the old shard the move has already
-- read it, so a change saved there would be lost. In the new shard the copy does not count until the
-- directory has switched the route, and a request with an outdated route can find it before that.
ALTER TABLE customer_account ADD COLUMN migration_id uuid;

-- The same kind of fence as registration_fence, for the copy in the new shard. A move writes COPIED in
-- the transaction of the copy, and giving up on it writes ABANDONED. Only one of them can come first,
-- so a slow request cannot leave a copy behind after its move was undone.
CREATE TABLE account_move_fence (
    migration_id uuid PRIMARY KEY,
    outcome varchar(9) NOT NULL CHECK (outcome IN ('COPIED', 'ABANDONED')),
    decided_at timestamp with time zone NOT NULL
);
