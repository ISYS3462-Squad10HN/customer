-- Stays in another squad's room, booked through the PMS. The room's owner collects the payment, so
-- these orders never enter the CP capture or settlement queues.
CREATE TABLE IF NOT EXISTS commerce_partner_order (
  id uuid PRIMARY KEY,
  customer_id uuid NOT NULL,
  squad_code text NOT NULL,
  provider_id uuid NOT NULL,
  room_id uuid NOT NULL,
  city_code text NOT NULL,
  check_in date NOT NULL,
  check_out date NOT NULL CHECK (check_out > check_in),
  quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 20),
  adults integer NOT NULL,
  children integer NOT NULL,
  -- Contact details for the owner's booking. Erased as soon as they are no longer needed.
  guest jsonb,
  replaces_order_id uuid REFERENCES commerce_partner_order(id),
  status text NOT NULL DEFAULT 'QUOTE_PENDING' CHECK (status IN (
    'QUOTE_PENDING','QUOTE_UNANSWERED','QUOTE_REFUSED','QUOTED','EXPIRED','SUPERSEDED',
    'OUTCOME_UNKNOWN','PENDING_APPROVAL','CONFIRMED','NOT_BOOKED','CANCELLED')),
  failure_code text,
  quote_id uuid UNIQUE,
  payment_session_id uuid UNIQUE,
  payment_url text,
  amount_minor bigint CHECK (amount_minor > 0),
  currency text,
  policy text,
  expires_at timestamptz,
  opened_at timestamptz,
  create_result text CHECK (create_result IN ('CREATED','FAILED')),
  pms_booking_id text,
  booking_id uuid UNIQUE,
  cancellation text CHECK (cancellation IN ('REQUESTED','REFUSED')),
  -- When the customer first asked. The owner judges its policy by this time, so it never changes.
  cancel_requested_at timestamptz,
  cancellation_refusal text,
  deny_reason text,
  cancelled_by text,
  cancellation_reason text,
  refund_status text CHECK (refund_status IN ('PENDING','SUCCEEDED','FAILED')),
  refund_amount_minor bigint,
  refund_failure text,
  refund_version bigint NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS commerce_partner_order_history
  ON commerce_partner_order(customer_id, created_at DESC);
CREATE INDEX IF NOT EXISTS commerce_partner_order_open
  ON commerce_partner_order(expires_at) WHERE status IN ('QUOTE_PENDING','QUOTE_UNANSWERED','QUOTED');
-- One order has one replacement, unless the owner refused to price the last one.
CREATE UNIQUE INDEX IF NOT EXISTS commerce_partner_order_replacement
  ON commerce_partner_order(replaces_order_id) WHERE status <> 'QUOTE_REFUSED';

-- One row is one logical PMS request. Every resend keeps its correlation ID and payload.
-- OPEN is still being sent, EXHAUSTED only waits for a late answer, ANSWERED is finished.
CREATE TABLE IF NOT EXISTS commerce_partner_command (
  correlation_id uuid PRIMARY KEY,
  order_id uuid NOT NULL REFERENCES commerce_partner_order(id),
  kind text NOT NULL CHECK (kind IN ('QUOTE','CREATE','CANCEL')),
  payload jsonb NOT NULL,
  attempt integer NOT NULL DEFAULT 0,
  sent_at timestamptz,
  acknowledged boolean NOT NULL DEFAULT false,
  due_at timestamptz NOT NULL DEFAULT now(),
  state text NOT NULL DEFAULT 'OPEN' CHECK (state IN ('OPEN','EXHAUSTED','ANSWERED')),
  UNIQUE (order_id, kind)
);
CREATE INDEX IF NOT EXISTS commerce_partner_command_due
  ON commerce_partner_command(due_at) WHERE state = 'OPEN';
