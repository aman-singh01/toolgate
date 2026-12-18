package io.github.amansingh01.toolgate.support;

import org.testcontainers.containers.PostgreSQLContainer;

/** One Postgres container for the whole test run (singleton pattern), shared by every Spring context. */
public final class PostgresContainer {

    /** Every Spring context in the test run shares this database, so they share one master key too. */
    public static final String TEST_MASTER_KEY = "dGVzdC1tYXN0ZXIta2V5LTMyLWJ5dGVzLWxvbmchISE=";

    public static final PostgreSQLContainer<?> INSTANCE = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        INSTANCE.start();
    }

    private PostgresContainer() {
    }
}
