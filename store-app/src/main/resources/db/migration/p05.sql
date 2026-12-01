-- Additive P05 migration, explicit maintenance only. Existing rows are never reset.
CREATE TABLE cancellation_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL UNIQUE REFERENCES store_order(id), source varchar(20) NOT NULL, reason varchar(100) NOT NULL,
    state varchar(30) NOT NULL, previous_status varchar(30) NOT NULL, previous_step varchar(30) NOT NULL,
    delivery_safe boolean NOT NULL, picked_up boolean NOT NULL, complete boolean NOT NULL,
    attempts integer NOT NULL, next_attempt_at timestamptz NOT NULL, attention_code varchar(100)
);
CREATE INDEX idx_cancellation_due ON cancellation_record(complete,next_attempt_at);
CREATE TABLE refund_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL UNIQUE REFERENCES store_order(id), operation_id uuid NOT NULL UNIQUE,
    amount numeric(20,2) NOT NULL, currency varchar(3) NOT NULL,
    original_transaction_ref varchar(255), refund_transaction_ref varchar(255), state varchar(30) NOT NULL
);
CREATE TABLE recovery_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    kind varchar(20) NOT NULL, resource_id uuid NOT NULL, rounds integer NOT NULL, next_attempt_at timestamptz NOT NULL,
    UNIQUE(kind,resource_id)
);
