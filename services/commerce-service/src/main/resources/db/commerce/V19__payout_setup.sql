-- A payout account that Commerce asked Stripe to create and has not seen finished. Holds no email.
CREATE TABLE IF NOT EXISTS commerce_payout_setup (
    provider_id uuid PRIMARY KEY,
    attempt uuid NOT NULL,
    started_at timestamptz NOT NULL DEFAULT now()
);
