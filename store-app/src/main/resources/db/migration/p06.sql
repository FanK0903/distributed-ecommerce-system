-- Explicit additive maintenance only. Existing business data is preserved.
CREATE TABLE admin_action (
    id uuid PRIMARY KEY, version bigint NOT NULL, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    request_id uuid NOT NULL UNIQUE, actor_id uuid NOT NULL, order_id uuid, resource_id uuid NOT NULL,
    action varchar(30) NOT NULL, previous_state varchar(30) NOT NULL, next_state varchar(30) NOT NULL,
    reason varchar(200) NOT NULL, fingerprint varchar(64) NOT NULL
);
CREATE INDEX idx_admin_action_created ON admin_action(created_at);
