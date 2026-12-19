-- Refresh sessions (#82), as REFRESH_SESSION in Customer-Data-Model.md. Each row is one refresh
-- token. A sign-in starts a family; every rotation revokes the presented token and adds the next
-- one to the same family. Only the SHA-256 hash of a token is stored.
CREATE TABLE refresh_session (
    session_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL REFERENCES customer_account (customer_id) ON DELETE CASCADE,
    token_hash char(64) NOT NULL UNIQUE,
    family_id uuid NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    revoked_at timestamp with time zone
);

CREATE INDEX refresh_session_customer ON refresh_session (customer_id, family_id);
