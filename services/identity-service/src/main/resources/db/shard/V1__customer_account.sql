-- Account shard schema. Apply the same script to shard A and shard B.
-- Entities follow the M1 report, Figure 8. SSO_IDENTITY, REFRESH_SESSION and AVATAR arrive with
-- #20, #82 and #102. The shard is selected from country_of_residence.
CREATE TABLE customer_account (
    customer_id uuid PRIMARY KEY,
    -- Stored in lower case, so uniqueness ignores letter case.
    email varchar(254) NOT NULL UNIQUE,
    dial_code varchar(5) NOT NULL,
    phone_number varchar(12) NOT NULL,
    country_of_residence char(2) NOT NULL,
    birthday date NOT NULL,
    passport_number_enc bytea,
    password_hash varchar(255),
    auth_method varchar(10) NOT NULL CHECK (auth_method IN ('LOCAL', 'GOOGLE')),
    role varchar(10) NOT NULL CHECK (role IN ('CUSTOMER', 'ADMIN')),
    status varchar(18) NOT NULL CHECK (status IN ('PENDING_ACTIVATION', 'ACTIVE')),
    created_at timestamp with time zone NOT NULL,
    version integer NOT NULL DEFAULT 0,
    UNIQUE (dial_code, phone_number),
    CHECK (auth_method <> 'LOCAL' OR password_hash IS NOT NULL)
);

-- Only the SHA-256 hash of a token is stored; the raw token exists in the email and the outbox.
CREATE TABLE one_time_token (
    token_hash char(64) PRIMARY KEY,
    customer_id uuid NOT NULL REFERENCES customer_account (customer_id) ON DELETE CASCADE,
    purpose varchar(14) NOT NULL CHECK (purpose IN ('ACTIVATION', 'PASSWORD_RESET')),
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone
);

-- Outbox (M1 report, section 5.6): the delivery intent commits with the account. The token is
-- sealed with the service key until the intent is accepted, then cleared.
CREATE TABLE outbox (
    message_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL REFERENCES customer_account (customer_id) ON DELETE CASCADE,
    recipient varchar(254) NOT NULL,
    sealed_token bytea,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    created_at timestamp with time zone NOT NULL,
    sent_at timestamp with time zone,
    CHECK ((sent_at IS NULL) = (sealed_token IS NOT NULL))
);

CREATE INDEX outbox_pending ON outbox (sent_at, created_at);
