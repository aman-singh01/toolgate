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
 * The throughput comparison in docs/design.md: what the v0.3 check before every call costs, with and
 * without the 2 second tool list cache. Not part of the normal build, because it takes a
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

    record Setup(String name, String auditMode, String sessionStore, int instances, boolean recheck, String maxAge) {
    }

    @Test
    void compareSetups() throws Exception {
        List<Setup> setups = List.of(
                new Setup("v0.2: no check before calls", "BATCHED", "MEMORY", 1, false, "2s"),
                new Setup("v0.3: check before every call, tool list kept 2 s (default)", "BATCHED", "MEMORY", 1, true, "2s"),
                new Setup("v0.3: check before every call, tool list fetched every time (0 s)", "BATCHED", "MEMORY", 1, true, "0s"),
                new Setup("v0.3: two instances sharing sessions in Redis", "BATCHED", "REDIS", 2, true, "2s"));
        List<Integer> agents = List.of(1, 8, 32, 128);
        int calls = Integer.parseInt(System.getProperty("bench.calls", "4000"));
        Map<Setup, List<List<LoadLevel>>> results = new LinkedHashMap<>();
        int runs = 0;

        // The first round only warms up the JVM, so the setup that happens to go first isn't
        // measured cold. Each later round is kept, and the table shows the median of them: on one
        // shared machine a single round can be a quarter off either way.
        int rounds = Integer.getInteger("bench.rounds", 4);
        for (int round = 1; round <= rounds; round++) {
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
                AttackLab attackLab = new AttackLab(lab, gateways.getFirst(), System.out::println).spreadLoadOver(gateways)
                        .signInAs(PostgresContainer.TEST_AGENT_TOKEN);
                List<LoadLevel> levels = attackLab.loadTest(new AttackLab.Settings(0, 0, agents, calls));
                // Rare connection resets between toolgate and the lab server on one machine are
                // reported in the table rather than failing the run; anything more is a bug.
                levels.forEach(level -> assertThat(level.errors()).as("errors in %s", setup.name())
                        .isLessThanOrEqualTo(Math.max(1, level.calls() / 1000)));
                if (round > 1) {
                    results.computeIfAbsent(setup, k -> new ArrayList<>()).add(levels);
                }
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
        results.forEach((setup, kept) -> {
            md.append("| ").append(setup.name()).append(" |");
            for (int level = 0; level < agents.size(); level++) {
                int index = level;
                md.append(String.format(" %,.0f |", median(kept.stream().mapToDouble(r -> r.get(index).gatewayPerSecond()))));
            }
            md.append(String.format(" %.1f ms | %d |%n",
                    median(kept.stream().mapToDouble(r -> r.getLast().gateway().p95())),
                    kept.stream().flatMap(List::stream).mapToInt(LoadLevel::errors).sum()));
        });
        md.append("\nCalls per second through toolgate, median of ").append(rounds - 1).append(" rounds; ")
                .append(calls).append(" calls per level, ")
                .append(Runtime.getRuntime().availableProcessors())
                .append(" CPU cores shared by the agents, the lab servers, toolgate, Postgres and Redis.\n");
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve("throughput.md"), md);
        System.out.println(md);
    }

    static double median(java.util.stream.DoubleStream values) {
        double[] sorted = values.sorted().toArray();
        int mid = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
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
                        "--toolgate.agents.bootstrap-token=" + PostgresContainer.TEST_AGENT_TOKEN,
                        "--toolgate.agents.bootstrap-owner=" + PostgresContainer.TEST_AGENT_OWNER,
                        "--toolgate.agents.bootstrap-token=" + PostgresContainer.TEST_AGENT_TOKEN,
                        "--toolgate.agents.bootstrap-owner=" + PostgresContainer.TEST_AGENT_OWNER,
                        "--toolgate.secrets.master-key=" + PostgresContainer.TEST_MASTER_KEY,
                        "--toolgate.pinning.mode=TRUST_ON_FIRST_USE",
                        "--toolgate.policy.rule-of-two=STRICT",
                        "--toolgate.audit.write-mode=" + setup.auditMode(),
                        "--toolgate.sessions.store=" + setup.sessionStore(),
                        "--toolgate.pinning.recheck-on-call=" + setup.recheck(),
                        "--toolgate.pinning.recheck-max-age=" + setup.maxAge(),
                        "--toolgate.sessions.redis-url=" + RedisContainer.url(),
                        "--toolgate.sessions.redis-key-prefix=" + keyPrefix,
                        "--TOOLGATE_LAB_URL=http://127.0.0.1:" + lab.port(),
                        "--logging.level.io.github.amansingh01.toolgate.audit=WARN");
    }
}
