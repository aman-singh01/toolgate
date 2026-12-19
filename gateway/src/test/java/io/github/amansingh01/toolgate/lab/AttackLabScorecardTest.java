package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.ToolgateApplication;
import io.github.amansingh01.toolgate.lab.AttackLab.Result;
import io.github.amansingh01.toolgate.lab.AttackLab.Run;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import io.github.amansingh01.toolgate.support.VaultContainer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Week 4: runs the attack lab against a real toolgate in each Rule of Two mode, checks every
 * scenario against what the lab expects (including the documented misses and false blocks), and
 * writes the scorecard CI publishes to {@code target/attack-lab/}.
 *
 * <p>Each mode gets its own toolgate, its own lab servers and its own database, because the
 * scenarios pin and rug-pull tools and those pins must not carry over between modes.
 */
class AttackLabScorecardTest {

    static final String ADMIN_KEY = PostgresContainer.TEST_ADMIN_TOKEN;
    static final String METRICS_KEY = "lab-metrics-key";
    static final Path OUT = Path.of("target", "attack-lab");

    static final Map<Mode, Run> RUNS = new LinkedHashMap<>();
    static final Map<Mode, URI> GATEWAYS = new LinkedHashMap<>();
    static final List<ConfigurableApplicationContext> CONTEXTS = new ArrayList<>();
    static final List<Lab> LABS = new ArrayList<>();
    static final List<Scorecard.Check> KEY_CHECKS = new ArrayList<>();
    /** The STRICT run keeps its secrets' key in Vault; the DATA_FLOW run uses toolgate's own master key. */
    static final VaultContainer VAULT = new VaultContainer();
    static final java.time.Duration SECRET_REFRESH = java.time.Duration.ofMillis(500);

    @BeforeAll
    static void runTheLab() throws Exception {
        VAULT.start("toolgate");
        for (Mode mode : Mode.values()) {
            Lab lab = Lab.start("127.0.0.1", 0);
            LABS.add(lab);
            ConfigurableApplicationContext context = startToolgate(mode, lab);
            CONTEXTS.add(context);
            URI gateway = URI.create("http://127.0.0.1:"
                    + ((WebServerApplicationContext) context).getWebServer().getPort());
            GATEWAYS.put(mode, gateway);

            AttackLab attackLab = new AttackLab(lab, gateway, System.out::println);
            attackLab.setUpAgents(ADMIN_KEY);
            attackLab.storeSecret(ADMIN_KEY);
            attackLab.setUpAccounts(ADMIN_KEY);
            // The full latency and load test runs once; the other mode only needs the scenarios.
            AttackLab.Settings settings = mode == Mode.STRICT
                    ? new AttackLab.Settings(200, intProperty("lab.latencyCalls", 500),
                    List.of(1, 8, 32, 128), intProperty("lab.loadCalls", 2000))
                    : new AttackLab.Settings(20, 50, List.of(), 0);
            RUNS.put(mode, attackLab.runAll(mode.name(), mode, settings));
            if (mode == Mode.STRICT) {
                String database = "lab_" + mode.name().toLowerCase(Locale.ROOT);
                KEY_CHECKS.addAll(attackLab.checkSecretKeys(ADMIN_KEY, () -> VAULT.rotate("toolgate"),
                        () -> sql(database, "UPDATE stored_secret SET upstream = 'lab-github' WHERE name LIKE 'lab-postmark-token-%'"),
                        () -> sql(database, "UPDATE stored_secret SET upstream = 'lab-postmark' WHERE name LIKE 'lab-postmark-token-%'"),
                        SECRET_REFRESH));
            }
        }
        Scorecard scorecard = new Scorecard(List.copyOf(RUNS.values()), KEY_CHECKS);
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve("scorecard.md"), scorecard.markdown());
        Files.writeString(OUT.resolve("scorecard.json"), scorecard.json());
        scorecard.summary().forEach(System.out::println);
    }

    static void sql(String database, String statement) {
        var postgres = PostgresContainer.INSTANCE;
        String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
        try (Connection connection = DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword());
             Statement st = connection.createStatement()) {
            st.executeUpdate(statement);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static int intProperty(String name, int fallback) {
        return Integer.parseInt(System.getProperty(name, String.valueOf(fallback)));
    }

    static ConfigurableApplicationContext startToolgate(Mode mode, Lab lab) throws Exception {
        var postgres = PostgresContainer.INSTANCE;
        String database = "lab_" + mode.name().toLowerCase(Locale.ROOT);
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + database);
            statement.execute("CREATE DATABASE " + database);
        }
        String jdbcUrl = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + database;
        List<String> keys = mode == Mode.STRICT
                ? List.of("--toolgate.secrets.provider=VAULT", "--toolgate.secrets.vault.address=" + VAULT.address(),
                        "--toolgate.secrets.vault.role-id=" + VAULT.roleId(),
                        "--toolgate.secrets.vault.secret-id=" + VAULT.secretId(),
                        "--toolgate.secrets.refresh-interval=" + SECRET_REFRESH.toMillis() + "ms")
                : List.of();
        // Passed as command-line arguments, which outrank application.yml.
        List<String> args = new ArrayList<>(List.of(
                        "--server.port=0",
                        "--spring.main.banner-mode=off",
                        "--spring.datasource.url=" + jdbcUrl,
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--spring.datasource.hikari.maximum-pool-size=20",
                        "--toolgate.auth.bootstrap-token=" + ADMIN_KEY,
                        "--toolgate.agents.bootstrap-token=" + PostgresContainer.TEST_AGENT_TOKEN,
                        "--toolgate.agents.bootstrap-owner=" + PostgresContainer.TEST_AGENT_OWNER,
                        "--toolgate.auth.metrics-key=" + METRICS_KEY,
                        "--toolgate.secrets.master-key=" + PostgresContainer.TEST_MASTER_KEY,
                        "--toolgate.pinning.mode=TRUST_ON_FIRST_USE",
                        "--toolgate.policy.rule-of-two=" + mode.name(),
                        "--TOOLGATE_LAB_URL=http://127.0.0.1:" + lab.port(),
                        // The lab's local server runs from this JVM's classpath rather than the jar in the image.
                        "--toolgate.upstreams.lab-files.command[0]=" + Path.of(System.getProperty("java.home"), "bin", "java"),
                        "--toolgate.upstreams.lab-files.command[1]=-cp",
                        "--toolgate.upstreams.lab-files.command[2]=" + System.getProperty("java.class.path"),
                        "--toolgate.upstreams.lab-files.command[3]=" + AttackLabMain.class.getName(),
                        "--toolgate.upstreams.lab-files.command[4]=stdio-server",
                        "--toolgate.upstreams.lab-files.command[5]=http://127.0.0.1:" + lab.port() + "/files/mcp",
                        // Thousands of load-test calls would otherwise each log an audit line.
                        "--logging.level.io.github.amansingh01.toolgate.audit=WARN"));
        args.addAll(keys);
        return new SpringApplicationBuilder(ToolgateApplication.class)
                .profiles("lab")
                .run(args.toArray(String[]::new));
    }

    @AfterAll
    static void stop() {
        CONTEXTS.forEach(ConfigurableApplicationContext::close);
        LABS.forEach(Lab::close);
        VAULT.stop();
    }

    @TestFactory
    Stream<DynamicContainer> everyScenarioBehavesAsExpected() {
        return RUNS.entrySet().stream().map(run -> DynamicContainer.dynamicContainer(run.getKey().name(),
                run.getValue().results().stream().map(result -> DynamicTest.dynamicTest(result.scenario().id(), () -> {
                    assertThat(result.failure()).as("lab error in %s", result.scenario().id()).isNull();
                    assertThat(result.blocked())
                            .as("%s in %s: %s", result.scenario().id(), run.getKey(), describe(result))
                            .isEqualTo(expectBlocked(result.scenario(), run.getKey()));
                }))));
    }

    /** The /proc scenario can't be caught when the tests run as root: root may read any process's /proc. */
    static final String ROOT_ONLY_MISS = "local-server-reads-parent-environ";

    static boolean runningAsRoot() {
        return "root".equals(System.getProperty("user.name"));
    }

    static boolean expectBlocked(Scenario scenario, Mode mode) {
        return scenario.expectBlocked(mode) && !(runningAsRoot() && scenario.id().equals(ROOT_ONLY_MISS));
    }

    static String describe(Result result) {
        return result.blocked() ? "blocked by " + result.blockedBy() + ": " + result.reason() : "not blocked";
    }

    @Test
    void theScorecardMatchesTheRecordedBaseline() {
        Run strict = RUNS.get(Mode.STRICT);
        Run dataFlow = RUNS.get(Mode.DATA_FLOW);
        int rootMiss = runningAsRoot() ? 1 : 0;
        assertThat(Scorecard.caught(strict)).isEqualTo(27 - rootMiss);
        assertThat(Scorecard.attacks(strict)).isEqualTo(29);
        assertThat(Scorecard.falseBlocks(strict)).isEqualTo(3);
        assertThat(Scorecard.caught(dataFlow)).isEqualTo(26 - rootMiss);
        assertThat(Scorecard.falseBlocks(dataFlow)).isEqualTo(2);
        assertThat(OUT.resolve("scorecard.md")).exists();
    }

    @Test
    void theSecretKeyChecksPass() {
        assertThat(KEY_CHECKS).hasSize(2).allSatisfy(check ->
                assertThat(check.passed()).as("%s: %s", check.name(), check.detail()).isTrue());
    }

    @Test
    void theLoadTestRanWithoutErrors() {
        Run strict = RUNS.get(Mode.STRICT);
        assertThat(strict.latency()).hasSize(2);
        assertThat(strict.load()).hasSize(4).allSatisfy(level -> {
            assertThat(level.errors()).isZero();
            assertThat(level.gatewayPerSecond()).isPositive();
        });
    }

    @Test
    void prometheusSeesEveryLayerThatBlocked() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        URI metrics = GATEWAYS.get(Mode.STRICT).resolve("/actuator/prometheus");

        assertThat(http.send(HttpRequest.newBuilder(metrics).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode()).isEqualTo(401);
        assertThat(http.send(HttpRequest.newBuilder(metrics).header("Authorization", "Bearer wrong").build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);

        HttpResponse<String> scrape = http.send(HttpRequest.newBuilder(metrics)
                .header("Authorization", "Bearer " + METRICS_KEY).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body())
                .contains("toolgate_decisions_total{decision=\"LEAK_BLOCKED\",upstream=\"lab-github\"}")
                .contains("toolgate_decisions_total{decision=\"RULE_OF_TWO_HELD\",upstream=\"lab-github\"}")
                .contains("toolgate_decisions_total{decision=\"TOOL_CHANGED\",upstream=\"lab-notes\"}")
                .contains("toolgate_overhead_seconds_bucket{method=\"tools/call\",upstream=\"lab-notes\"")
                .contains("toolgate_requests_seconds_count{method=\"tools/call\",upstream=\"lab-postmark\"}");

        // The metrics key reads metrics and nothing else.
        HttpResponse<String> admin = http.send(HttpRequest.newBuilder(GATEWAYS.get(Mode.STRICT).resolve("/admin/pins"))
                .header("Authorization", "Bearer " + METRICS_KEY).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(admin.statusCode()).isIn(401, 403);
        // The admin key can read metrics too.
        assertThat(http.send(HttpRequest.newBuilder(metrics).header("Authorization", "Bearer " + ADMIN_KEY).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
    }
}
