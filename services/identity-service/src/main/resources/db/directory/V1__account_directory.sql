-- Account directory from the M1 report, Figure 8 (Customer-Data-Model.md, "Identity and Profile").
-- MIGRATION_JOURNAL arrives with shard-changing profile edits (#97).
CREATE TABLE account_route (
    customer_id uuid PRIMARY KEY,
    shard_id varchar(1) NOT NULL CHECK (shard_id IN ('A', 'B')),
    routing_version integer NOT NULL DEFAULT 1 CHECK (routing_version > 0),
    moved_at timestamp with time zone
);

CREATE TABLE login_identifier (
    identifier_type varchar(5) NOT NULL CHECK (identifier_type IN ('EMAIL', 'PHONE', 'SSO')),
    normalized_value varchar(300) NOT NULL,
    customer_id uuid NOT NULL REFERENCES account_route (customer_id) ON DELETE CASCADE,
    PRIMARY KEY (identifier_type, normalized_value)
);

CREATE INDEX login_identifier_customer ON login_identifier (customer_id);

-- Supporting record, not a Figure 8 entity: the directory and shards are separate databases, so
-- this marks a route whose shard account is not confirmed yet. Removed when registration completes.
CREATE TABLE registration_reservation (
    customer_id uuid PRIMARY KEY REFERENCES account_route (customer_id) ON DELETE CASCADE,
    reserved_at timestamp with time zone NOT NULL
);
