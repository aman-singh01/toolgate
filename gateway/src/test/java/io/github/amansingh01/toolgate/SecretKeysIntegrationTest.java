package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.support.FakeMcpServer;
import io.github.amansingh01.toolgate.support.McpTestClient;
import io.github.amansingh01.toolgate.support.PostgresContainer;
import io.github.amansingh01.toolgate.support.VaultContainer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * v0.4: the key that protects stored secrets lives in Vault, not in toolgate, and rotating it
 * keeps every secret usable. Runs against a real Vault (dev mode) and a database of its own.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SecretKeysIntegrationTest {

    static final String ADMIN = "tg_keys-test-bootstrap-token-0123456789abc";
    static final String AGENT = "tga_keys-test-bootstrap-agent-0123456789abc";
    static final String DATABASE = "keys_vault";
    static final String REAL = "sk_" + "live" + "_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUvWx";
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final FakeMcpServer PAY = new FakeMcpServer().tool("charge", "Charge a card.");
    static final FakeMcpServer MAIL = new FakeMcpServer().tool("send", "Send an email.");
    static VaultContainer vault;
    static ConfigurableApplicationContext context;
    static int port;
    static String base;
    static String decoy;

    @BeforeAll
    static void start() throws Exception {
        vault = new VaultContainer().start("toolgate");
        context = AccountsIntegrationTest.toolgate(AccountsIntegrationTest.freshDatabase(DATABASE),
                "--toolgate.auth.bootstrap-token=" + ADMIN,
                "--toolgate.agents.bootstrap-token=" + AGENT,
                "--toolgate.upstreams.pay.url=" + PAY.url(),
                "--toolgate.upstreams.mail.url=" + MAIL.url(),
                "--toolgate.secrets.provider=VAULT",
                "--toolgate.secrets.vault.address=" + vault.address(),
                "--toolgate.secrets.vault.role-id=" + vault.roleId(),
                "--toolgate.secrets.vault.secret-id=" + vault.secretId(),
                // The shared test master key is set too (by toolgate(...)), only so rows made before
                // v0.4 can move to Vault; new secrets never use it.
                "--toolgate.secrets.refresh-interval=500ms");
        port = ((WebServerApplicationContext) context).getWebServer().getPort();
        base = "http://127.0.0.1:" + port;
    }

    @AfterAll
    static void stop() {
        context.close();
        vault.stop();
        PAY.close();
        MAIL.close();
    }

    @Test
    @Order(1)
    void aSecretIsEncryptedWithItsOwnDataKeyWrappedByVault() throws Exception {
        HttpResponse<String> stored = call("POST", "/admin/secrets",
                "{\"name\":\"pay-key\",\"value\":\"" + REAL + "\",\"upstream\":\"pay\",\"tools\":[\"charge\"]}");
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(201);
        decoy = MAPPER.readTree(stored.body()).path("decoy").asText();

        Row row = row("pay-key");
        assertThat(row.version).isEqualTo(2);
        assertThat(row.keyRef).isEqualTo("vault:toolgate");
        assertThat(row.wrapped).startsWith("vault:v1:");
        assertThat(new String(row.ciphertext, StandardCharsets.ISO_8859_1)).doesNotContain("sk_live");

        assertThat(charge(decoy)).isEqualTo(REAL);
        JsonNode keys = MAPPER.readTree(call("GET", "/admin/secrets/keys", null).body());
        assertThat(keys.path("provider").asText()).isEqualTo("vault");
        assertThat(keys.path("needRotation").asInt()).isZero();
    }

    @Test
    @Order(2)
    void rotatingTheVaultKeyKeepsEverySecretWorkingWhileCallsGoOn() throws Exception {
        vault.rotate("toolgate");
        assertThat(MAPPER.readTree(call("GET", "/admin/secrets/keys", null).body()).path("needRotation").asInt()).isEqualTo(1);

        McpTestClient agent = new McpTestClient(port, null, AGENT);
        String session = agent.initialize("pay");
        agent.listTools("pay", session);
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> load = pool.submit(() -> {
                while (running.get()) {
                    var reply = agent.call("pay", session, "charge", args(decoy));
                    if (reply.error().isMissingNode()) {
                        ok.incrementAndGet();
                    } else {
                        failed.incrementAndGet();
                    }
                }
            });
            Thread.sleep(300);
            JsonNode rotation = MAPPER.readTree(call("POST", "/admin/secrets/rotate", null).body());
            assertThat(rotation.path("rewrapped").asInt()).isEqualTo(1);
            assertThat(rotation.path("failed")).isEmpty();
            Thread.sleep(1_500);
            running.set(false);
            load.get();
        }
        assertThat(failed.get()).as("calls refused while the key rotated").isZero();
        assertThat(ok.get()).isPositive();

        Row row = row("pay-key");
        assertThat(row.wrapped).startsWith("vault:v2:");
        assertThat(charge(decoy)).isEqualTo(REAL);
        assertThat(MAPPER.readTree(call("GET", "/admin/secrets/keys", null).body()).path("needRotation").asInt()).isZero();
        assertThat(MAPPER.readTree(call("GET", "/admin/audit?decision=SECRET_KEYS_ROTATED", null).body())
                .path("content").size()).isEqualTo(1);
    }

    @Test
    @Order(3)
    void aSecretFromBeforeV04MovesFromTheMasterKeyToVault() throws Exception {
        String legacyDecoy = "sk_" + "live" + "_legacyDecoy0123456789abcdefghijklm";
        String legacyReal = "sk_" + "live" + "_REALlegacy0123456789abcdefghijklm";
        insertLegacy("old-pay-key", legacyReal, "pay", legacyDecoy);
        Thread.sleep(1_000);
        assertThat(charge(legacyDecoy)).as("still usable before rotation").isEqualTo(legacyReal);
        assertThat(call("GET", "/admin/secrets/keys", null).body()).contains("master key (before v0.4)");

        JsonNode rotation = MAPPER.readTree(call("POST", "/admin/secrets/rotate", null).body());
        assertThat(rotation.path("upgraded").asInt()).isEqualTo(1);
        Row row = row("old-pay-key");
        assertThat(row.version).isEqualTo(2);
        assertThat(row.keyRef).isEqualTo("vault:toolgate");
        assertThat(charge(legacyDecoy)).isEqualTo(legacyReal);
    }

    @Test
    @Order(4)
    void aRowMovedToAnotherDestinationInTheDatabaseIsNeverDecrypted() throws Exception {
        // Someone with write access to the database points the secret at a server they control.
        execute("UPDATE stored_secret SET upstream = 'mail' WHERE name = 'pay-key'");
        try {
            Thread.sleep(1_500);
            McpTestClient agent = new McpTestClient(port, null, AGENT);
            String session = agent.initialize("mail");
            agent.listTools("mail", session);
            var sent = agent.call("mail", session, "send", args(decoy));
            assertThat(sent.error().path("data").path("outcome").asText()).isEqualTo("CREDENTIAL_LEAK");
            assertThat(MAIL.argumentsReceived("send").toString()).doesNotContain(REAL);
        } finally {
            execute("UPDATE stored_secret SET upstream = 'pay' WHERE name = 'pay-key'");
        }
    }

    // ---------------------------------------------------------------------------------------

    private static String charge(String key) {
        McpTestClient agent = new McpTestClient(port, null, AGENT);
        String session = agent.initialize("pay");
        agent.listTools("pay", session);
        var reply = agent.call("pay", session, "charge", args(key));
        assertThat(reply.error().isMissingNode()).as(reply.body().toString()).isTrue();
        var received = PAY.argumentsReceived("charge");
        return received.get(received.size() - 1).path("api_key").asText();
    }

    private static ObjectNode args(String key) {
        ObjectNode args = MAPPER.createObjectNode();
        args.put("amount", "500");
        args.put("api_key", key);
        return args;
    }

    record Row(int version, String keyRef, String wrapped, byte[] ciphertext) {
    }

    private static Row row(String name) throws Exception {
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(
                "SELECT key_version, key_ref, wrapped_key, ciphertext FROM stored_secret WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Row(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getBytes(4));
            }
        }
    }

    /** A row exactly as toolgate 0.3 stored it: encrypted directly with the master key. */
    private static void insertLegacy(String name, String value, String upstream, String decoy) throws Exception {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Base64.getDecoder().decode(PostgresContainer.TEST_MASTER_KEY), "AES"),
                new GCMParameterSpec(128, nonce));
        cipher.updateAAD(("toolgate-secret:v1:" + name + "@" + upstream).getBytes(StandardCharsets.UTF_8));
        byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement("INSERT INTO stored_secret "
                + "(name, upstream, allowed_tools, decoy, ciphertext, nonce, key_version, status, created_at, created_by) "
                + "VALUES (?, ?, 'charge', ?, ?, ?, 1, 'ACTIVE', ?, 'v0.3')")) {
            ps.setString(1, name);
            ps.setString(2, upstream);
            ps.setString(3, decoy);
            ps.setBytes(4, ciphertext);
            ps.setBytes(5, nonce);
            ps.setObject(6, java.sql.Timestamp.from(Instant.now()));
            ps.executeUpdate();
        }
    }

    private static void execute(String sql) throws Exception {
        try (Connection c = connect(); var st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private static Connection connect() throws Exception {
        var postgres = PostgresContainer.INSTANCE;
        return DriverManager.getConnection("jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432)
                + "/" + DATABASE, postgres.getUsername(), postgres.getPassword());
    }

    private static HttpResponse<String> call(String method, String path, String body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + ADMIN)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
