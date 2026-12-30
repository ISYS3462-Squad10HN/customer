-- A payout account that Commerce asked Stripe to create and has not seen finished. Holds no email.
CREATE TABLE IF NOT EXISTS commerce_payout_setup (
    provider_id uuid PRIMARY KEY,
    attempt uuid NOT NULL,
    started_at timestamptz NOT NULL DEFAULT now()
);

-- How a person resolved an attempt whose result stayed unknown. Rows are never changed or removed.
CREATE TABLE IF NOT EXISTS commerce_payout_setup_closed (
    attempt uuid PRIMARY KEY,
    provider_id uuid NOT NULL,
    started_at timestamptz NOT NULL,
    closed_at timestamptz NOT NULL DEFAULT now(),
    outcome text NOT NULL CHECK (outcome IN ('NOT_CREATED', 'LINKED')),
    closed_by text NOT NULL CHECK (btrim(closed_by) <> ''),
    checked_by text NOT NULL CHECK (btrim(checked_by) <> '' AND checked_by <> closed_by),
    evidence text NOT NULL CHECK (btrim(evidence) <> '')
);
