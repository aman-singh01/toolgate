package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.ToolgateApplication;
import io.github.amansingh01.toolgate.lab.AttackLab.LoadLevel;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import io.github.amansingh01.toolgate.support.RedisContainer;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The v0.2 throughput comparison in the README. Not part of the normal build, because it takes a
 * few minutes and its numbers depend on the machine:
 *
 * <pre>mvn -pl gateway -am verify -Dbench=true -Dtest=ThroughputBenchmarkTest -Dsurefire.failIfNoSpecifiedTests=false</pre>
 *
 * Each setup gets a fresh database and lab, and runs the same load test as the scorecard. Results
 * go to {@code gateway/target/benchmark/throughput.md}.
 */
@EnabledIfSystemProperty(named = "bench", matches = "true")
class ThroughputBenchmarkTest {

    static final String ADMIN_KEY = PostgresContainer.TEST_ADMIN_TOKEN;
    static final Path OUT = Path.of("target", "benchmark");

    record Setup(String name, String auditMode, String sessionStore, int instances) {
    }

    @Test
    void compareSetups() throws Exception {
        List<Setup> setups = List.of(
                new Setup("v0.1: audit row written on every call, sessions in memory", "SYNC", "MEMORY", 1),
                new Setup("v0.2: batched audit writes, sessions in memory", "BATCHED", "MEMORY", 1),
                new Setup("v0.2: batched audit writes, sessions in Redis", "BATCHED", "REDIS", 1),
                new Setup("v0.2: two instances sharing sessions in Redis", "BATCHED", "REDIS", 2));
        List<Integer> agents = List.of(1, 8, 32, 128);
        int calls = Integer.parseInt(System.getProperty("bench.calls", "4000"));
        Map<Setup, List<LoadLevel>> results = new LinkedHashMap<>();
        int runs = 0;

        // Two rounds, keeping the second: the first round warms up the JVM, so the setup that
        // happens to go first isn't measured cold.
        for (int round = 1; round <= 2; round++) {
        for (Setup setup : setups) {
            runs++;
            String database = "bench_" + runs;
            Lab lab = Lab.start("127.0.0.1", 0);
            List<ConfigurableApplicationContext> contexts = new ArrayList<>();
            try {
                createDatabase(database);
                List<URI> gateways = new ArrayList<>();
                for (int i = 0; i < setup.instances(); i++) {
                    ConfigurableApplicationContext context = start(setup, lab, database, "bench" + runs + ":");
                    contexts.add(context);
                    gateways.add(URI.create("http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort()));
                }
                System.out.println("Round " + round + ", " + setup.name() + ":");
                AttackLab attackLab = new AttackLab(lab, gateways.getFirst(), System.out::println).spreadLoadOver(gateways);
                List<LoadLevel> levels = attackLab.loadTest(new AttackLab.Settings(0, 0, agents, calls));
                // Rare connection resets between toolgate and the lab server on one machine are
                // reported in the table rather than failing the run; anything more is a bug.
                levels.forEach(level -> assertThat(level.errors()).as("errors in %s", setup.name())
                        .isLessThanOrEqualTo(Math.max(1, level.calls() / 1000)));
                results.put(setup, levels);
            } finally {
                contexts.forEach(ConfigurableApplicationContext::close);
                lab.close();
            }
        }
        }

        StringBuilder md = new StringBuilder("| Setup |");
        agents.forEach(a -> md.append(' ').append(a).append(a == 1 ? " agent |" : " agents |"));
        md.append(" p95 at ").append(agents.getLast()).append(" agents | Errors |\n|---|");
        agents.forEach(a -> md.append("---:|"));
        md.append("---:|---:|\n");
        results.forEach((setup, levels) -> {
            md.append("| ").append(setup.name()).append(" |");
            levels.forEach(l -> md.append(String.format(" %,.0f |", l.gatewayPerSecond())));
            md.append(String.format(" %.1f ms | %d |%n", levels.getLast().gateway().p95(),
                    levels.stream().mapToInt(LoadLevel::errors).sum()));
        });
        md.append("\nCalls per second through toolgate; ").append(calls).append(" calls per level, ")
                .append(Runtime.getRuntime().availableProcessors())
                .append(" CPU cores shared by the agents, the lab servers, toolgate, Postgres and Redis.\n");
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve("throughput.md"), md);
        System.out.println(md);
    }

    static void createDatabase(String database) throws Exception {
        var postgres = PostgresContainer.INSTANCE;
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + database);
            statement.execute("CREATE DATABASE " + database);
        }
    }

    static ConfigurableApplicationContext start(Setup setup, Lab lab, String database, String keyPrefix) {
        var postgres = PostgresContainer.INSTANCE;
        String jdbcUrl = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
        return new SpringApplicationBuilder(ToolgateApplication.class)
                .profiles("lab")
                .run(
                        "--server.port=0",
                        "--spring.main.banner-mode=off",
                        "--spring.datasource.url=" + jdbcUrl,
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--spring.datasource.hikari.maximum-pool-size=20",
                        "--toolgate.auth.bootstrap-token=" + ADMIN_KEY,
                        "--toolgate.secrets.master-key=" + PostgresContainer.TEST_MASTER_KEY,
                        "--toolgate.pinning.mode=TRUST_ON_FIRST_USE",
                        "--toolgate.policy.rule-of-two=STRICT",
                        "--toolgate.audit.write-mode=" + setup.auditMode(),
                        "--toolgate.sessions.store=" + setup.sessionStore(),
                        "--toolgate.sessions.redis-url=" + RedisContainer.url(),
                        "--toolgate.sessions.redis-key-prefix=" + keyPrefix,
                        "--TOOLGATE_LAB_URL=http://127.0.0.1:" + lab.port(),
                        "--logging.level.io.github.amansingh01.toolgate.audit=WARN");
    }
}
