package io.github.amansingh01.toolgate.support;

import org.testcontainers.containers.PostgreSQLContainer;

/** One Postgres container for the whole test run (singleton pattern), shared by every Spring context. */
public final class PostgresContainer {

    public static final PostgreSQLContainer<?> INSTANCE = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        INSTANCE.start();
    }

    private PostgresContainer() {
    }
}
