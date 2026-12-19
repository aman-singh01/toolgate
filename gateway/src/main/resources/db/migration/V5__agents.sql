-- v0.4: every agent signs in. Each has its own token (stored only as a SHA-256 hash) or an
-- OAuth client id, an owner (the person responsible for it), and its own rules: which servers
-- and tools it may use and how many calls a minute it may make.
CREATE TABLE agent (
    id               BIGSERIAL PRIMARY KEY,
    name             VARCHAR(64)  NOT NULL,
    display_name     VARCHAR(200),
    owner            VARCHAR(64)  NOT NULL,
    token_hash       VARCHAR(64),
    token_hint       VARCHAR(16),
    oauth_client_id  VARCHAR(255),
    allowed_servers  TEXT         NOT NULL,
    allowed_tools    TEXT         NOT NULL,
    calls_per_minute INTEGER,
    enabled          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL,
    created_by       VARCHAR(64)  NOT NULL,
    token_issued_at  TIMESTAMPTZ,
    disabled_at      TIMESTAMPTZ,
    disabled_by      VARCHAR(64),
    last_used_at     TIMESTAMPTZ,
    version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_agent_name UNIQUE (name),
    CONSTRAINT uq_agent_token UNIQUE (token_hash),
    CONSTRAINT uq_agent_oauth_client UNIQUE (oauth_client_id),
    CONSTRAINT ck_agent_calls_per_minute CHECK (calls_per_minute IS NULL OR calls_per_minute > 0)
);

-- Which agent opened each MCP session. A session id only works for the agent that opened it, so
-- an agent that learns another agent's session id can't ride along on it.
CREATE TABLE agent_session_binding (
    upstream    VARCHAR(100) NOT NULL,
    session_id  VARCHAR(255) NOT NULL,
    agent_name  VARCHAR(64)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (upstream, session_id)
);
CREATE INDEX ix_agent_session_binding_created ON agent_session_binding (created_at);

-- Which agent did it: on every audit row of agent traffic, and on every held call.
ALTER TABLE audit_event ADD COLUMN agent_name VARCHAR(64);
CREATE INDEX ix_audit_agent_name ON audit_event (agent_name);
ALTER TABLE approval_request ADD COLUMN agent_name VARCHAR(64);
