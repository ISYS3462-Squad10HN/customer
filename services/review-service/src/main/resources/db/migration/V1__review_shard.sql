-- Review-owned shard schema. Apply once to each primary, before enabling adapters.
-- This is a versioned SQL migration, not automatic Spring schema initialization.
BEGIN;
CREATE TABLE review_eligibility (
    order_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL,
    provider_id text NOT NULL CHECK (btrim(provider_id) <> ''),
    reservation_revision bigint NOT NULL CHECK (reservation_revision > 0),
    reservation_status text NOT NULL CHECK (reservation_status IN (
        'PENDING_APPROVAL', 'CONFIRMED', 'REJECTED', 'CANCELLED_BY_CUSTOMER',
        'CANCELLED_BY_PROVIDER', 'UNKNOWN')),
    eligible_from date,
    property_time_zone text,
    conflicting_revision boolean NOT NULL DEFAULT false,
    UNIQUE (order_id, customer_id, provider_id)
);
CREATE TABLE review (
    review_id uuid PRIMARY KEY,
    order_id uuid NOT NULL UNIQUE,
    provider_id text NOT NULL,
    customer_id uuid NOT NULL,
    overall smallint NOT NULL CHECK (overall BETWEEN 1 AND 5),
    service smallint CHECK (service BETWEEN 1 AND 5),
    friendliness smallint CHECK (friendliness BETWEEN 1 AND 5),
    room smallint CHECK (room BETWEEN 1 AND 5),
    comment text CHECK (char_length(comment) <= 10000),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL CHECK (updated_at >= created_at),
    FOREIGN KEY (order_id, customer_id, provider_id)
        REFERENCES review_eligibility (order_id, customer_id, provider_id)
);
CREATE INDEX review_provider_recent ON review (provider_id, created_at DESC, review_id DESC);
CREATE INDEX review_customer_recent ON review (customer_id, created_at DESC, review_id DESC);
CREATE TABLE feedback_option (
    option_code text PRIMARY KEY,
    category text NOT NULL CHECK (category IN ('SERVICE', 'FRIENDLINESS', 'ROOM')),
    star_group text NOT NULL CHECK (star_group IN ('1_2_STARS', '3_STARS', '4_5_STARS')),
    slot smallint NOT NULL CHECK (slot IN (1, 2)),
    label text NOT NULL,
    UNIQUE (category, star_group, slot)
);
INSERT INTO feedback_option VALUES
    ('SERVICE_SLOW','SERVICE','1_2_STARS',1,'Staff were slow to respond'),
    ('SERVICE_FOOD_POOR','SERVICE','1_2_STARS',2,'The food was poor'),
    ('SERVICE_ADEQUATE','SERVICE','3_STARS',1,'The service was adequate'),
    ('SERVICE_FOOD_OK','SERVICE','3_STARS',2,'The food was okay'),
    ('SERVICE_FOOD_DELICIOUS','SERVICE','4_5_STARS',1,'The food is delicious'),
    ('SERVICE_CONVENIENT','SERVICE','4_5_STARS',2,'The services are highly convenient and efficient'),
    ('STAFF_RUDE','FRIENDLINESS','1_2_STARS',1,'Staff were unfriendly'),
    ('STAFF_UNHELPFUL','FRIENDLINESS','1_2_STARS',2,'Staff did not help with requests'),
    ('STAFF_POLITE','FRIENDLINESS','3_STARS',1,'Staff were polite'),
    ('STAFF_AVAILABLE','FRIENDLINESS','3_STARS',2,'Staff were around when needed'),
    ('STAFF_WELCOMING','FRIENDLINESS','4_5_STARS',1,'The host was very welcoming'),
    ('STAFF_HELPFUL','FRIENDLINESS','4_5_STARS',2,'Staff went out of their way to help'),
    ('ROOM_DIRTY','ROOM','1_2_STARS',1,'The room was not clean'),
    ('ROOM_NOISY','ROOM','1_2_STARS',2,'The room was noisy'),
    ('ROOM_BASIC','ROOM','3_STARS',1,'The room was basic but fine'),
    ('ROOM_AS_PICTURED','ROOM','3_STARS',2,'The room matched the photos'),
    ('ROOM_CLEAN','ROOM','4_5_STARS',1,'The room was spotless'),
    ('ROOM_COMFORTABLE','ROOM','4_5_STARS',2,'The bed was very comfortable');
CREATE TABLE review_feedback (
    review_id uuid NOT NULL REFERENCES review (review_id) ON DELETE CASCADE,
    option_code text NOT NULL REFERENCES feedback_option (option_code),
    PRIMARY KEY (review_id, option_code)
);
-- Validate the final transaction state, so a score and its feedback can change together.
CREATE FUNCTION review_check_feedback() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM review r
        JOIN review_feedback f USING (review_id)
        JOIN feedback_option o USING (option_code)
        CROSS JOIN LATERAL (SELECT CASE o.category
            WHEN 'SERVICE' THEN r.service WHEN 'FRIENDLINESS' THEN r.friendliness
            WHEN 'ROOM' THEN r.room END AS score) s
        WHERE r.review_id = NEW.review_id AND
          (CASE WHEN s.score BETWEEN 1 AND 2 THEN '1_2_STARS'
                WHEN s.score = 3 THEN '3_STARS'
                WHEN s.score BETWEEN 4 AND 5 THEN '4_5_STARS' END)
          IS DISTINCT FROM o.star_group
    ) THEN
        RAISE EXCEPTION 'Feedback does not match rating' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER review_feedback_score_check
    AFTER INSERT OR UPDATE ON review_feedback DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION review_check_feedback();
CREATE CONSTRAINT TRIGGER review_score_feedback_check
    AFTER INSERT OR UPDATE ON review DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION review_check_feedback();
CREATE TABLE review_archive (
    review_id uuid PRIMARY KEY,
    order_id uuid NOT NULL UNIQUE,
    provider_id text NOT NULL,
    customer_id uuid NOT NULL,
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object'),
    archived_at timestamptz NOT NULL,
    FOREIGN KEY (order_id, customer_id, provider_id)
        REFERENCES review_eligibility (order_id, customer_id, provider_id)
);
-- Durable index handoff, committed together with the active insert or archive.
-- Revision 1 = active, 2 = archived. Keep the tombstone until the policy changes.
CREATE TABLE review_index_change (
    review_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL,
    provider_id text NOT NULL,
    created_at timestamptz NOT NULL,
    revision smallint NOT NULL CHECK (revision IN (1, 2)),
    delivered_revision smallint NOT NULL DEFAULT 0,
    CHECK (delivered_revision BETWEEN 0 AND revision)
);
CREATE INDEX review_index_pending ON review_index_change (review_id)
    WHERE delivered_revision < revision;
COMMIT;
