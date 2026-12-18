package io.github.amansingh01.toolgate.support;

import org.testcontainers.containers.GenericContainer;

/** One Redis for the whole test run, for the tests that share sessions between instances. */
public final class RedisContainer {

    public static final GenericContainer<?> INSTANCE = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        INSTANCE.start();
    }

    private RedisContainer() {
    }

    public static String url() {
        return "redis://" + INSTANCE.getHost() + ":" + INSTANCE.getMappedPort(6379);
    }
}
