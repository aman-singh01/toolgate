-- v0.3: one account per person instead of two shared keys. The token is stored only as its
-- SHA-256 hash; it is random and long, so a slow password hash buys nothing here.
CREATE TABLE account (
    id              BIGSERIAL PRIMARY KEY,
    username        VARCHAR(64)  NOT NULL,
    display_name    VARCHAR(200),
    role            VARCHAR(16)  NOT NULL,
    token_hash      VARCHAR(64)  NOT NULL,
    token_hint      VARCHAR(16)  NOT NULL,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL,
    created_by      VARCHAR(64)  NOT NULL,
    token_issued_at TIMESTAMPTZ  NOT NULL,
    disabled_at     TIMESTAMPTZ,
    disabled_by     VARCHAR(64),
    last_used_at    TIMESTAMPTZ,
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_account_username UNIQUE (username),
    CONSTRAINT uq_account_token UNIQUE (token_hash),
    CONSTRAINT ck_account_role CHECK (role IN ('ADMIN', 'APPROVER', 'VIEWER'))
);

-- Who did it: the person behind an admin action, an approval, or a call that went through
-- because someone approved it.
ALTER TABLE audit_event ADD COLUMN actor VARCHAR(64);
CREATE INDEX ix_audit_actor ON audit_event (actor);
