CREATE TABLE regional_event (
    event_id uuid PRIMARY KEY,
    name varchar(200) NOT NULL,
    description varchar(4000) NOT NULL,
    city varchar(100) NOT NULL,
    country varchar(2) NOT NULL,
    city_code varchar(6) NOT NULL,
    time_zone text NOT NULL,
    start_date date NOT NULL,
    end_date date NOT NULL CHECK (end_date >= start_date),
    revision integer NOT NULL CHECK (revision > 0),
    schedule_version integer NOT NULL CHECK (schedule_version > 0),
    deleted_at timestamp with time zone
);

-- Durable policy changes for the job adapter; no partner messages are sent by this migration.
CREATE TABLE regional_event_schedule_change (
    event_id uuid NOT NULL REFERENCES regional_event(event_id),
    schedule_version integer NOT NULL,
    change_type varchar(9) NOT NULL,
    PRIMARY KEY (event_id, schedule_version)
);
