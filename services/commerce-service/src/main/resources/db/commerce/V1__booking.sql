CREATE TABLE IF NOT EXISTS commerce_intent (
  id uuid PRIMARY KEY,
  customer_id uuid NOT NULL,
  current_handle uuid NOT NULL,
  booking_id uuid,
  UNIQUE (id, customer_id)
);

CREATE TABLE IF NOT EXISTS commerce_quote (
  id uuid PRIMARY KEY,
  intent_id uuid NOT NULL,
  customer_id uuid NOT NULL,
  FOREIGN KEY (intent_id, customer_id) REFERENCES commerce_intent(id, customer_id),
  provider_id uuid NOT NULL,
  room_id uuid NOT NULL,
  city_code text NOT NULL,
  check_in date NOT NULL,
  check_out date NOT NULL CHECK (check_out > check_in),
  room_quantity integer NOT NULL CHECK (room_quantity > 0),
  adults integer NOT NULL CHECK (adults > 0),
  children integer NOT NULL CHECK (children >= 0),
  CHECK (room_quantity <= adults::bigint + children),
  owner_quote_id text NOT NULL,
  room_name text NOT NULL,
  premium boolean NOT NULL,
  membership_valid_until timestamptz,
  discount_id text,
  repriced boolean NOT NULL,
  currency text NOT NULL,
  amount_minor bigint NOT NULL CHECK (amount_minor > 0),
  discount_amount_minor bigint NOT NULL CHECK (discount_amount_minor >= 0),
  expires_at timestamptz NOT NULL
);

CREATE TABLE IF NOT EXISTS commerce_booking (
  id uuid PRIMARY KEY,
  customer_id uuid NOT NULL,
  quote_id uuid NOT NULL REFERENCES commerce_quote(id),
  payment_id uuid NOT NULL UNIQUE,
  status text NOT NULL,
  provider_booking_id uuid,
  revision bigint NOT NULL DEFAULT 0,
  check_in date NOT NULL,
  check_out date NOT NULL,
  currency text NOT NULL,
  amount_minor bigint NOT NULL,
  provider_id uuid NOT NULL,
  room_id uuid NOT NULL,
  city_code text NOT NULL,
  room_quantity integer NOT NULL,
  adults integer NOT NULL,
  children integer NOT NULL,
  room_name text NOT NULL,
  discount_amount_minor bigint NOT NULL,
  review_id uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS commerce_booking_by_customer ON commerce_booking(customer_id, id DESC);

CREATE TABLE IF NOT EXISTS commerce_booking_request (
  customer_id uuid NOT NULL,
  operation text NOT NULL,
  request_key varchar(128) NOT NULL,
  fingerprint text NOT NULL,
  target uuid,
  PRIMARY KEY (customer_id, operation, request_key)
);
