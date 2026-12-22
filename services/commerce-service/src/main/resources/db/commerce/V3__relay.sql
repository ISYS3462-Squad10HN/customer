CREATE TABLE IF NOT EXISTS commerce_demo_processor (
 id uuid NOT NULL,
 operation text NOT NULL,
 original text,
 reference text NOT NULL UNIQUE,
 currency text NOT NULL,
 amount_minor bigint NOT NULL,
 state text NOT NULL,
 PRIMARY KEY (id,operation)
);
CREATE TABLE IF NOT EXISTS commerce_outbox (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 kind text NOT NULL,
 aggregate_id uuid NOT NULL,
 dedup_key text NOT NULL,
 payload jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 published_at timestamptz,
 UNIQUE(kind, dedup_key)
);
CREATE INDEX IF NOT EXISTS commerce_outbox_pending ON commerce_outbox(id) WHERE published_at IS NULL;
CREATE TABLE IF NOT EXISTS commerce_inbox (
 source text NOT NULL,
 event_id text NOT NULL,
 received_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(source,event_id)
);
CREATE TABLE IF NOT EXISTS commerce_session (
 token_hash text PRIMARY KEY,
 customer_id uuid NOT NULL,
 expires_at timestamptz NOT NULL
);
CREATE TABLE IF NOT EXISTS commerce_demo_owner (
 booking_id uuid PRIMARY KEY,
 reservation_id uuid UNIQUE,
 revision bigint NOT NULL,
 status text NOT NULL
);
