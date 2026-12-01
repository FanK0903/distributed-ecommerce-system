-- P04 additive migration; explicit maintenance command only.

CREATE TABLE order_delivery_address (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    address_line varchar(255) NOT NULL,
    city varchar(255) NOT NULL,
    postal_code varchar(255) NOT NULL,
    country_code varchar(2) NOT NULL,
    UNIQUE (order_id)
);

CREATE TABLE stock_observation (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    warehouse_id uuid NOT NULL,
    available integer,
    on_hand integer,
    reserved integer,
    observed_at timestamptz NOT NULL,
    error_code varchar(100),
    UNIQUE (order_id, warehouse_id)
);

CREATE TABLE order_allocation (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    warehouse_id uuid NOT NULL,
    allocation_attempt integer NOT NULL,
    quantity integer NOT NULL,
    reserve_operation_id uuid NOT NULL,
    commit_operation_id uuid NOT NULL,
    state varchar(30) NOT NULL,
    reservation_ref varchar(255),
    UNIQUE (order_id, allocation_attempt, warehouse_id),
    UNIQUE (reserve_operation_id),
    UNIQUE (commit_operation_id)
);

CREATE TABLE payment_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    operation_id uuid NOT NULL,
    from_account varchar(255) NOT NULL,
    store_account varchar(255) NOT NULL,
    amount numeric(20,2) NOT NULL,
    currency varchar(3) NOT NULL,
    status varchar(30) NOT NULL,
    transaction_ref varchar(255),
    UNIQUE (order_id),
    UNIQUE (operation_id)
);

CREATE TABLE delivery_record (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    order_id uuid NOT NULL REFERENCES store_order(id),
    request_id uuid NOT NULL,
    ready_operation_id uuid NOT NULL,
    delivery_ref varchar(255),
    stage varchar(30) NOT NULL,
    pickup_arranged boolean NOT NULL,
    pickup_scheduled_at timestamptz,
    first_send_attempt_at timestamptz,
    inventory_ready boolean NOT NULL,
    last_sequence bigint NOT NULL,
    UNIQUE (order_id),
    UNIQUE (request_id),
    UNIQUE (ready_operation_id)
);
