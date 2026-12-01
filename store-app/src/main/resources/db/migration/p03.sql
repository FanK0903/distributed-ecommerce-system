-- Explicit P03 migration. Never run by ordinary application startup.

CREATE TABLE external_operation (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    operation_id uuid NOT NULL,
    business_key varchar(255) NOT NULL,
    type varchar(30) NOT NULL,
    expected_step varchar(30) NOT NULL,
    target_id uuid,
    resource_id uuid,
    request_json text NOT NULL,
    request_fingerprint varchar(64) NOT NULL,
    state varchar(30) NOT NULL,
    attempts integer NOT NULL,
    next_attempt_at timestamptz NOT NULL,
    lease_token uuid,
    lease_until timestamptz,
    last_error_code varchar(100),
    response_json text,
    UNIQUE (operation_id),
    UNIQUE (order_id, business_key)
);

CREATE INDEX idx_operation_due ON external_operation (state,next_attempt_at);

CREATE TABLE operation_attempt (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    operation_id uuid NOT NULL,
    lease_token uuid NOT NULL,
    state varchar(30) NOT NULL,
    response_json text,
    reason_code varchar(100),
    applied boolean NOT NULL,
    UNIQUE (operation_id, lease_token)
);

CREATE TABLE outbox_message (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    message_id uuid NOT NULL,
    business_key varchar(255) NOT NULL,
    exchange_name varchar(255) NOT NULL,
    routing_key varchar(255) NOT NULL,
    body_base64 text NOT NULL,
    correlation_id varchar(64) NOT NULL,
    retry_attempt integer NOT NULL,
    state varchar(30) NOT NULL,
    attempts integer NOT NULL,
    next_attempt_at timestamptz NOT NULL,
    lease_token uuid,
    lease_until timestamptz,
    published_at timestamptz,
    last_error_code varchar(100),
    UNIQUE (business_key)
);

CREATE INDEX idx_outbox_due ON outbox_message (state,next_attempt_at);

CREATE TABLE inbox_message (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    consumer_name varchar(100) NOT NULL,
    message_id uuid NOT NULL,
    fingerprint varchar(64) NOT NULL,
    processed_at timestamptz NOT NULL,
    UNIQUE (consumer_name, message_id)
);

CREATE TABLE notification_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    notification_id uuid NOT NULL,
    business_key varchar(255) NOT NULL,
    recipient varchar(254) NOT NULL,
    type varchar(30) NOT NULL,
    status varchar(30) NOT NULL,
    command_fingerprint varchar(64) NOT NULL,
    command_json text NOT NULL,
    sent_at timestamptz,
    last_error_code varchar(100),
    UNIQUE (notification_id),
    UNIQUE (business_key)
);

CREATE TABLE delivery_event_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    event_id uuid NOT NULL,
    request_id uuid NOT NULL,
    delivery_ref varchar(255) NOT NULL,
    sequence bigint NOT NULL,
    payload_json text NOT NULL,
    fingerprint varchar(64) NOT NULL,
    applied boolean NOT NULL,
    UNIQUE (event_id),
    UNIQUE (delivery_ref, sequence)
);

CREATE TABLE message_failure (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    consumer_name varchar(100) NOT NULL,
    source_fingerprint varchar(64) NOT NULL,
    message_id uuid NOT NULL,
    body_base64 text NOT NULL,
    correlation_id varchar(64) NOT NULL,
    attempts integer NOT NULL,
    replay_generation integer NOT NULL,
    state varchar(30) NOT NULL,
    last_error_code varchar(100) NOT NULL,
    UNIQUE (consumer_name, source_fingerprint)
);
