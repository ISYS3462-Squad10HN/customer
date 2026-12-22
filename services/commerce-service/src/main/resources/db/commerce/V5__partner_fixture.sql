-- Owner-collected rehearsal. These orders never enter the CP capture or settlement queues.
CREATE TABLE IF NOT EXISTS commerce_demo_partner (
  id uuid PRIMARY KEY,
  customer_id uuid NOT NULL,
  owner_squad text NOT NULL,
  provider_id uuid NOT NULL,
  room_id uuid NOT NULL,
  city_code text NOT NULL,
  quote_id uuid NOT NULL UNIQUE,
  session_id uuid NOT NULL UNIQUE,
  relay_id text NOT NULL UNIQUE,
  reservation_id uuid UNIQUE,
  replaces uuid UNIQUE REFERENCES commerce_demo_partner(id),
  check_in date NOT NULL,
  check_out date NOT NULL CHECK (check_out > check_in),
  quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 4),
  adults integer NOT NULL,
  children integer NOT NULL,
  amount_minor bigint NOT NULL CHECK (amount_minor > 0),
  currency text NOT NULL,
  policy text NOT NULL,
  expires_at timestamptz NOT NULL,
  requested_at timestamptz,
  status text NOT NULL DEFAULT 'QUOTED',
  funds text NOT NULL DEFAULT 'UNPAID',
  funds_version bigint NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS commerce_partner_history ON commerce_demo_partner(customer_id, created_at DESC);
