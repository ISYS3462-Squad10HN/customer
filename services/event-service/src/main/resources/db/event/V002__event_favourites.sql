CREATE TABLE regional_event_favourite (
    favourite_id uuid PRIMARY KEY,
    customer_id uuid NOT NULL,
    event_id uuid NOT NULL REFERENCES regional_event(event_id),
    favourited_at timestamp with time zone NOT NULL,
    active boolean NOT NULL,
    planning_pending boolean NOT NULL,
    UNIQUE (customer_id, event_id),
    CHECK (active OR NOT planning_pending)
);

CREATE INDEX regional_event_favourite_page
    ON regional_event_favourite (customer_id, active, favourited_at DESC, favourite_id DESC);

-- Planning is pending on the favourite until the scheduler computes the due time.
-- Only a dispatched job (SENT) may be matched to a provider reply.
CREATE TABLE regional_event_suggestion_job (
    favourite_id uuid PRIMARY KEY REFERENCES regional_event_favourite(favourite_id),
    schedule_version integer NOT NULL CHECK (schedule_version > 0),
    correlation_id uuid UNIQUE,
    due_at timestamp with time zone NOT NULL,
    status varchar(9) NOT NULL CHECK (status IN ('SCHEDULED', 'SENT', 'CANCELLED')),
    CHECK (status <> 'SENT' OR correlation_id IS NOT NULL)
);

CREATE INDEX regional_event_suggestion_job_due
    ON regional_event_suggestion_job (status, due_at);
