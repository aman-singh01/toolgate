package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * v0.3: one account per person instead of two shared keys. Runs on databases of its own, so the
 * bootstrap admin is the only admin and the "last admin" rule can be tested.
 */
class AccountsIntegrationTest {

    static final String BOOTSTRAP = "tg_accounts-test-bootstrap-token-0123456789";
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final List<ConfigurableApplicationContext> CONTEXTS = new ArrayList<>();
    static String base;

    @BeforeAll
    static void start() throws Exception {
        ConfigurableApplicationContext context = toolgate(freshDatabase("accounts_main"), "--toolgate.auth.bootstrap-token=" + BOOTSTRAP);
        base = "http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    @AfterAll
    static void stop() {
        CONTEXTS.forEach(ConfigurableApplicationContext::close);
    }

    @Test
    void anAdminCreatesAnAccountAndItsTokenIsShownOnce() throws Exception {
        HttpResponse<String> created = call("POST", "/admin/accounts", BOOTSTRAP,
                "{\"username\":\"Meera\",\"displayName\":\"Meera Iyer\",\"role\":\"viewer\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        JsonNode body = MAPPER.readTree(created.body());
        String token = body.path("token").asText();
        assertThat(token).startsWith("tg_").hasSize(46);
        assertThat(body.path("account").path("username").asText()).isEqualTo("meera");
        assertThat(body.path("account").path("tokenHint").asText()).isEqualTo(token.substring(0, 7) + "…");

        JsonNode me = MAPPER.readTree(call("GET", "/admin/me", token, null).body());
        assertThat(me.path("username").asText()).isEqualTo("meera");
        assertThat(me.path("role").asText()).isEqualTo("VIEWER");

        // Listed without the token, and stored only as its hash.
        String list = call("GET", "/admin/accounts", BOOTSTRAP, null).body();
        assertThat(list).contains("meera").doesNotContain(token);
        assertThat(storedHash("meera")).isEqualTo(sha256(token)).isNotEqualTo(token);

        assertThat(call("POST", "/admin/accounts", BOOTSTRAP, "{\"username\":\"meera\",\"role\":\"VIEWER\"}").statusCode())
                .isEqualTo(409);
        assertThat(call("POST", "/admin/accounts", BOOTSTRAP, "{\"username\":\"x\",\"role\":\"VIEWER\"}").statusCode())
                .isEqualTo(400);
        assertThat(call("POST", "/admin/accounts", BOOTSTRAP, "{\"username\":\"kiran\",\"role\":\"OWNER\"}").statusCode())
                .isEqualTo(400);
    }

    @Test
    void eachRoleReachesOnlyWhatItShould() throws Exception {
        String viewer = create("view-only", "VIEWER");
        String approver = create("decider", "APPROVER");

        assertThat(call("GET", "/admin/pins", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/audit", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/approvals", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/sessions", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/admin/approvals/1/approve", viewer, null).statusCode()).isEqualTo(403);
        assertThat(call("GET", "/admin/secrets", viewer, null).statusCode()).isEqualTo(403);
        assertThat(call("POST", "/admin/secrets", viewer, "{}").statusCode()).isEqualTo(403);
        assertThat(call("GET", "/admin/accounts", viewer, null).statusCode()).isEqualTo(403);

        assertThat(call("POST", "/admin/approvals/999999/approve", approver, null).statusCode()).isEqualTo(404);
        assertThat(call("POST", "/admin/accounts", approver, "{\"username\":\"sneaky\",\"role\":\"ADMIN\"}").statusCode())
                .isEqualTo(403);
        assertThat(call("POST", "/admin/pins/1/approve", approver, "{\"hash\":\"x\"}").statusCode()).isEqualTo(403);
        assertThat(call("GET", "/actuator/prometheus", approver, null).statusCode()).isEqualTo(403);
        assertThat(call("GET", "/actuator/prometheus", BOOTSTRAP, null).statusCode()).isEqualTo(200);
    }

    @Test
    void aDisabledAccountIsLockedOutAtOnce() throws Exception {
        String token = create("leaving", "APPROVER");
        assertThat(call("GET", "/admin/me", token, null).statusCode()).isEqualTo(200);

        assertThat(call("POST", "/admin/accounts/leaving/disable", BOOTSTRAP, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/me", token, null).statusCode()).isEqualTo(401);
        assertThat(call("POST", "/admin/approvals/1/approve", token, null).statusCode()).isEqualTo(401);

        assertThat(call("POST", "/admin/accounts/leaving/enable", BOOTSTRAP, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/admin/me", token, null).statusCode()).isEqualTo(200);
    }

    @Test
    void aNewTokenReplacesTheOldOne() throws Exception {
        String old = create("rotator", "VIEWER");
        HttpResponse<String> rotated = call("POST", "/admin/me/token", old, null);
        assertThat(rotated.statusCode()).isEqualTo(200);
        String fresh = MAPPER.readTree(rotated.body()).path("token").asText();
        assertThat(fresh).isNotEqualTo(old);
        assertThat(call("GET", "/admin/me", old, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/admin/me", fresh, null).statusCode()).isEqualTo(200);

        // An admin can issue anyone a new token, for a person who lost theirs.
        String reissued = MAPPER.readTree(call("POST", "/admin/accounts/rotator/token", BOOTSTRAP, null).body())
                .path("token").asText();
        assertThat(call("GET", "/admin/me", fresh, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/admin/me", reissued, null).statusCode()).isEqualTo(200);
    }

    @Test
    void theLastAdminCantBeLockedOut() throws Exception {
        assertThat(call("POST", "/admin/accounts/admin/disable", BOOTSTRAP, null).statusCode()).isEqualTo(409);
        assertThat(call("POST", "/admin/accounts/admin/role", BOOTSTRAP, "{\"role\":\"VIEWER\"}").statusCode())
                .isEqualTo(409);

        // With a second admin, either one can step down.
        String second = create("second-admin", "ADMIN");
        assertThat(call("POST", "/admin/accounts/second-admin/role", BOOTSTRAP, "{\"role\":\"APPROVER\"}").statusCode())
                .isEqualTo(200);
        assertThat(call("GET", "/admin/accounts", second, null).statusCode()).isEqualTo(403);
    }

    @Test
    void theAuditLogSaysWhoDidWhat() throws Exception {
        String viewer = create("auditor", "VIEWER");
        call("POST", "/admin/me/token", viewer, null);

        JsonNode byAdmin = MAPPER.readTree(call("GET", "/admin/audit?actor=admin&decision=ACCOUNT_CREATED&size=200",
                BOOTSTRAP, null).body()).path("content");
        assertThat(byAdmin).anySatisfy(e -> assertThat(e.path("reason").asText())
                .isEqualTo("account 'auditor' created as VIEWER by admin"));
        JsonNode byViewer = MAPPER.readTree(call("GET", "/admin/audit?actor=auditor", BOOTSTRAP, null).body()).path("content");
        assertThat(byViewer).singleElement().satisfies(e -> {
            assertThat(e.path("decision").asText()).isEqualTo("TOKEN_ISSUED");
            assertThat(e.path("actor").asText()).isEqualTo("auditor");
        });
    }

    @Test
    void refusesToStartWithNoWayToSignIn() throws Exception {
        String empty = freshDatabase("accounts_empty");
        assertThatThrownBy(() -> toolgate(empty)).hasStackTraceContaining("toolgate has no accounts yet");
        assertThatThrownBy(() -> toolgate(empty, "--toolgate.auth.bootstrap-token=tg_short"))
                .hasStackTraceContaining("at least 24 characters");
    }

    @Test
    void readsTheBootstrapTokenFromAFile() throws Exception {
        // As with a Docker or Kubernetes secret: one file per property, nothing in the environment.
        Path secrets = Files.createTempDirectory("toolgate-secrets");
        String token = "tg_from-a-file-0123456789abcdef0123456789";
        Files.writeString(secrets.resolve("toolgate.auth.bootstrap-token"), token);
        ConfigurableApplicationContext context = toolgate(freshDatabase("accounts_file"),
                "--TOOLGATE_SECRETS_DIR=" + secrets + "/");
        String url = "http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort();
        HttpResponse<String> me = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/admin/me"))
                .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
    }

    private static String create(String username, String role) throws Exception {
        HttpResponse<String> created = call("POST", "/admin/accounts", BOOTSTRAP,
                "{\"username\":\"" + username + "\",\"role\":\"" + role + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return MAPPER.readTree(created.body()).path("token").asText();
    }

    private static HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String freshDatabase(String name) throws Exception {
        var postgres = PostgresContainer.INSTANCE;
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + name);
            statement.execute("CREATE DATABASE " + name);
        }
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + name;
    }

    private static String storedHash(String username) throws Exception {
        var postgres = PostgresContainer.INSTANCE;
        String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/accounts_main";
        try (Connection connection = DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT token_hash FROM account WHERE username = '" + username + "'")) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static ConfigurableApplicationContext toolgate(String jdbcUrl, String... extra) {
        var postgres = PostgresContainer.INSTANCE;
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--spring.datasource.url=" + jdbcUrl,
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.datasource.hikari.maximum-pool-size=3",
                "--toolgate.secrets.master-key=" + PostgresContainer.TEST_MASTER_KEY));
        args.addAll(List.of(extra));
        ConfigurableApplicationContext context = new SpringApplicationBuilder(ToolgateApplication.class)
                .run(args.toArray(String[]::new));
        CONTEXTS.add(context);
        return context;
    }
}
