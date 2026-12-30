-- SSO_IDENTITY from the M1 report, Figure 8 (#20). Each SSO account has exactly one provider
-- identity and no local password, so it can never sign in with a password or receive a reset link.
CREATE TABLE sso_identity (
    customer_id uuid PRIMARY KEY REFERENCES customer_account (customer_id) ON DELETE CASCADE,
    provider varchar(10) NOT NULL CHECK (provider IN ('GOOGLE')),
    issuer varchar(100) NOT NULL,
    subject varchar(255) NOT NULL,
    display_name varchar(200),
    linked_at timestamp with time zone NOT NULL,
    UNIQUE (issuer, subject)
);

ALTER TABLE customer_account
    ADD CONSTRAINT sso_account_has_no_password CHECK (auth_method = 'LOCAL' OR password_hash IS NULL);
