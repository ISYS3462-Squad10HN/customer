-- MIGRATION_JOURNAL from the M1 report, Figure 8 (Customer-Data-Model.md, "Identity and Profile"; #97).
-- One row is one account on its way to the other shard. It is removed when the move has ended, so an
-- account has at most one. The phase decides how a move that stopped halfway ends: only a SWITCHED
-- move goes forward, and only a COPYING one can still become SWITCHED or UNDOING.
CREATE TABLE migration_journal (
    migration_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL UNIQUE REFERENCES account_route (customer_id),
    source_shard varchar(1) NOT NULL CHECK (source_shard IN ('A', 'B')),
    target_shard varchar(1) NOT NULL CHECK (target_shard IN ('A', 'B')),
    phase varchar(8) NOT NULL CHECK (phase IN ('COPYING', 'SWITCHED', 'UNDOING')),
    expected_routing_version integer NOT NULL,
    started_at timestamp with time zone NOT NULL,
    CHECK (source_shard <> target_shard)
);
-- Recovery goes through the open moves in this order.
CREATE INDEX migration_journal_started ON migration_journal (started_at, migration_id);
