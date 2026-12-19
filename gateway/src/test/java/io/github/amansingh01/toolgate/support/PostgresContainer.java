package io.github.amansingh01.toolgate.support;

import org.testcontainers.containers.PostgreSQLContainer;

/** One Postgres container for the whole test run (singleton pattern), shared by every Spring context. */
public final class PostgresContainer {

    /** Every Spring context in the test run shares this database, so they share one master key too. */
    public static final String TEST_MASTER_KEY = "dGVzdC1tYXN0ZXIta2V5LTMyLWJ5dGVzLWxvbmchISE=";

    /**
     * The bootstrap admin's token. Every context shares the database, and the bootstrap admin is
     * only created once, so every context has to use the same token.
     */
    public static final String TEST_ADMIN_TOKEN = "tg_test-bootstrap-admin-token-0123456789abcdef";

    /** The bootstrap agent's token, shared by every context for the same reason. It may use everything. */
    public static final String TEST_AGENT_TOKEN = "tga_test-bootstrap-agent-token-0123456789abcdef";

    /**
     * Who owns the bootstrap agent. Not the test admin, who approves held calls in many tests and
     * may not approve calls made by an agent they own.
     */
    public static final String TEST_AGENT_OWNER = "agent-owner";

    /**
     * Spring keeps every test context it has started, each with its own connection pool, so the
     * default of 100 connections runs out once enough test classes have run.
     */
    public static final PostgreSQLContainer<?> INSTANCE = new PostgreSQLContainer<>("postgres:16-alpine")
            .withCommand("postgres", "-c", "max_connections=400");

    static {
        INSTANCE.start();
    }

    private PostgresContainer() {
    }
}
