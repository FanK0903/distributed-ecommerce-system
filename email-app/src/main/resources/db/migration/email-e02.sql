CREATE TABLE email_maintenance_action (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamp(6) with time zone NOT NULL,
    updated_at timestamp(6) with time zone NOT NULL, request_id uuid NOT NULL UNIQUE,
    resource_id uuid NOT NULL, action varchar(40) NOT NULL, actor varchar(100) NOT NULL,
    reason varchar(200) NOT NULL, fingerprint varchar(64) NOT NULL,
    previous_state varchar(30) NOT NULL, next_state varchar(30) NOT NULL
);
