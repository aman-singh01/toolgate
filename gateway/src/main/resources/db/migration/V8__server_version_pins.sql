-- v0.4.1: an upstream can be pinned to the server version an admin reviewed, the way a lockfile
-- pins a package. The version the server reports when a session opens is compared with the
-- approved one; while they differ, the server's tools are held.
CREATE TABLE server_pin (
    id                BIGSERIAL PRIMARY KEY,
    upstream          VARCHAR(100) NOT NULL,
    server_name       VARCHAR(255),
    approved_version  VARCHAR(255) NOT NULL,
    reported_version  VARCHAR(255) NOT NULL,
    first_seen_at     TIMESTAMPTZ  NOT NULL,
    last_seen_at      TIMESTAMPTZ  NOT NULL,
    decided_at        TIMESTAMPTZ  NOT NULL,
    decided_by        VARCHAR(100) NOT NULL,
    CONSTRAINT uq_server_pin UNIQUE (upstream)
);
