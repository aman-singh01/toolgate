-- Week 3: the agent-level session each audit event belongs to (spans upstreams when the agent
-- sends X-Toolgate-Session), and tool calls held by the Rule of Two until a person decides.
ALTER TABLE audit_event ADD COLUMN agent_session VARCHAR(255);
CREATE INDEX ix_audit_agent_session ON audit_event (agent_session);

CREATE TABLE approval_request (
    id             BIGSERIAL PRIMARY KEY,
    agent_session  VARCHAR(255) NOT NULL,
    upstream       VARCHAR(100) NOT NULL,
    tool_name      VARCHAR(255) NOT NULL,
    arguments_hash VARCHAR(64)  NOT NULL,
    arguments      TEXT,
    reason         TEXT         NOT NULL,
    status         VARCHAR(16)  NOT NULL,
    requested_at   TIMESTAMPTZ  NOT NULL,
    expires_at     TIMESTAMPTZ  NOT NULL,
    decided_at     TIMESTAMPTZ,
    decided_by     VARCHAR(100),
    note           TEXT,
    used_at        TIMESTAMPTZ,
    version        BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_approval_status CHECK (status IN ('PENDING', 'APPROVED', 'DENIED', 'USED', 'EXPIRED'))
);

-- At most one open request (waiting, or approved and not yet used) per exact call in a session.
CREATE UNIQUE INDEX uq_approval_open ON approval_request (agent_session, upstream, tool_name, arguments_hash)
    WHERE status IN ('PENDING', 'APPROVED');
CREATE INDEX ix_approval_status ON approval_request (status, requested_at);
