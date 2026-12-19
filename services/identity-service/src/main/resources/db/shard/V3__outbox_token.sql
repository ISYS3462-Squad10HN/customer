-- Activation resend (#191 review). Each message names the token it carries, so delivery can skip a
-- link that has expired, was used or was replaced. There is no foreign key: replacing a link
-- deletes its token, while the sent message stays as a delivery record.
ALTER TABLE outbox ADD COLUMN token_hash char(64);

-- Before this migration an account had exactly one activation token and one message.
UPDATE outbox SET token_hash = (
    SELECT t.token_hash FROM one_time_token t
    WHERE t.customer_id = outbox.customer_id AND t.purpose = 'ACTIVATION');

ALTER TABLE outbox ALTER COLUMN token_hash SET NOT NULL;
CREATE INDEX outbox_customer ON outbox (customer_id);
CREATE INDEX one_time_token_customer ON one_time_token (customer_id);
