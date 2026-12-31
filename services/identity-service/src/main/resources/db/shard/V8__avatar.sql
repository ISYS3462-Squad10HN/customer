-- The customer's picture (CP-PROFILE-M01, #102). Apply to shard A and shard B.
-- Always the converted 256x256 WebP, never the uploaded file. It is small enough to live beside the
-- account, so it is as private as the account and moves with it (#97).
CREATE TABLE avatar (
    customer_id uuid PRIMARY KEY REFERENCES customer_account (customer_id) ON DELETE CASCADE,
    image bytea NOT NULL CHECK (octet_length(image) BETWEEN 1 AND 51200),
    updated_at timestamp with time zone NOT NULL
);
