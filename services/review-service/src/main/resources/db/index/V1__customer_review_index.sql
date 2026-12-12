-- Apply to the separate Reviews-owned index database, not to Commerce or Identity.
BEGIN;
CREATE TABLE customer_review_index (
    review_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL,
    provider_id text NOT NULL,
    shard_id text NOT NULL CHECK (btrim(shard_id) <> ''),
    created_at timestamptz NOT NULL,
    revision smallint NOT NULL CHECK (revision IN (1, 2))
);
CREATE INDEX customer_review_index_active
    ON customer_review_index (customer_id, created_at DESC, review_id DESC)
    WHERE revision = 1;
COMMIT;
