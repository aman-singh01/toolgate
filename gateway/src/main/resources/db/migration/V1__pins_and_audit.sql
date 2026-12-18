-- One row per (upstream, tool): the approved definition and anything waiting for review.
CREATE TABLE tool_pin (
    id                 BIGSERIAL PRIMARY KEY,
    upstream           VARCHAR(100)  NOT NULL,
    tool_name          VARCHAR(255)  NOT NULL,
    status             VARCHAR(32)   NOT NULL,
    pinned_hash        VARCHAR(64),
    pinned_definition  TEXT,
    pending_hash       VARCHAR(64),
    pending_definition TEXT,
    first_seen_at      TIMESTAMPTZ   NOT NULL,
    last_seen_at       TIMESTAMPTZ   NOT NULL,
    decided_at         TIMESTAMPTZ,
    decided_by         VARCHAR(100),
    change_count       INTEGER       NOT NULL DEFAULT 0,
    version            BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uq_tool_pin UNIQUE (upstream, tool_name),
    CONSTRAINT ck_tool_pin_status CHECK (status IN ('APPROVED', 'PENDING_APPROVAL', 'CHANGED', 'REJECTED'))
);

CREATE INDEX ix_tool_pin_status ON tool_pin (status);

-- Append-only record of every decision toolgate made.
CREATE TABLE audit_event (
    id              BIGSERIAL PRIMARY KEY,
    occurred_at     TIMESTAMPTZ  NOT NULL,
    session_id      VARCHAR(255),
    upstream        VARCHAR(100) NOT NULL,
    method          VARCHAR(100),
    rpc_id          VARCHAR(255),
    tool_name       VARCHAR(255),
    decision        VARCHAR(32)  NOT NULL,
    reason          TEXT         NOT NULL,
    arguments       TEXT,
    upstream_status INTEGER,
    duration_ms     BIGINT
);

CREATE INDEX ix_audit_session ON audit_event (session_id);
CREATE INDEX ix_audit_tool ON audit_event (upstream, tool_name);
CREATE INDEX ix_audit_decision ON audit_event (decision);

-- The audit log is append-only: refuse updates and deletes at the database level too.
CREATE FUNCTION audit_event_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_event is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER audit_event_no_update_or_delete
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION audit_event_is_append_only();
