-- Real credentials, encrypted with AES-256-GCM, and the decoy the agent sees instead.
CREATE TABLE stored_secret (
    id            BIGSERIAL PRIMARY KEY,
    name          VARCHAR(100)  NOT NULL,
    upstream      VARCHAR(100)  NOT NULL,
    allowed_tools TEXT,
    decoy         VARCHAR(512)  NOT NULL,
    ciphertext    BYTEA         NOT NULL,
    nonce         BYTEA         NOT NULL,
    key_version   INTEGER       NOT NULL,
    status        VARCHAR(16)   NOT NULL,
    created_at    TIMESTAMPTZ   NOT NULL,
    created_by    VARCHAR(100)  NOT NULL,
    revoked_at    TIMESTAMPTZ,
    revoked_by    VARCHAR(100),
    version       BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uq_stored_secret_name UNIQUE (name),
    CONSTRAINT uq_stored_secret_decoy UNIQUE (decoy),
    CONSTRAINT ck_stored_secret_status CHECK (status IN ('ACTIVE', 'REVOKED'))
);
