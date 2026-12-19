package io.github.amansingh01.toolgate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.support.FakeMcpServer;
import io.github.amansingh01.toolgate.support.McpTestClient;
import io.github.amansingh01.toolgate.support.McpTestClient.Reply;
import io.github.amansingh01.toolgate.support.TestIssuer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * v0.4: every agent signs in, and each agent only gets what its rules allow. Runs on a database of
 * its own, with an OAuth issuer of its own standing in for Keycloak or Okta.
 */
class AgentsIntegrationTest {

    static final String ADMIN = "tg_agents-test-bootstrap-token-0123456789";
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final FakeMcpServer NOTES = new FakeMcpServer();
    static final FakeMcpServer MAIL = new FakeMcpServer().tool("send_email", "Send an email.");
    static final TestIssuer ISSUER = new TestIssuer();
    static final String RESOURCE = "https://toolgate.test/mcp";
    static ConfigurableApplicationContext context;
    static int port;
    static String base;

    @BeforeAll
    static void start() throws Exception {
        context = AccountsIntegrationTest.toolgate(AccountsIntegrationTest.freshDatabase("agents_main"),
                "--toolgate.auth.bootstrap-token=" + ADMIN,
                "--toolgate.upstreams.notes.url=" + NOTES.url(),
                "--toolgate.upstreams.mail.url=" + MAIL.url(),
                "--toolgate.agents.oauth.issuer=" + ISSUER.issuer(),
                "--toolgate.agents.oauth.resource=" + RESOURCE);
        port = ((WebServerApplicationContext) context).getWebServer().getPort();
        base = "http://127.0.0.1:" + port;
    }

    @AfterAll
    static void stop() {
        context.close();
        NOTES.close();
        MAIL.close();
        ISSUER.close();
    }

    @Test
    void anMcpRequestWithoutAnAgentTokenIsRefusedAndToldWhereToGetOne() throws Exception {
        Reply reply = new McpTestClient(port, null, null).request("notes", null, "tools/list", MAPPER.createObjectNode());
        assertThat(reply.status()).isEqualTo(401);

        HttpResponse<String> raw = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/mcp/notes"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        String challenge = raw.headers().firstValue("WWW-Authenticate").orElse("");
        assertThat(challenge).contains("resource_metadata=\"" + base + "/.well-known/oauth-protected-resource/mcp\"");

        JsonNode metadata = MAPPER.readTree(get("/.well-known/oauth-protected-resource/mcp", null).body());
        assertThat(metadata.path("resource").asText()).isEqualTo(RESOURCE);
        assertThat(metadata.path("authorization_servers").get(0).asText()).isEqualTo(ISSUER.issuer());
    }

    @Test
    void aPersonsTokenIsNotAnAgentsToken() {
        Reply reply = new McpTestClient(port, null, ADMIN).request("notes", null, "tools/list", MAPPER.createObjectNode());
        assertThat(reply.status()).isEqualTo(403);
    }

    @Test
    void anAgentGetsOnlyTheServersToolsAndCallsItsRulesAllow() throws Exception {
        String token = createAgent("{\"name\":\"reader\",\"servers\":[\"notes\"],\"tools\":[\"notes/search_*\"],"
                + "\"callsPerMinute\":3}");
        McpTestClient reader = new McpTestClient(port, null, token);
        String session = reader.initialize("notes");
        assertThat(session).isNotNull();

        assertThat(names(reader.listTools("notes", session))).containsExactly("search_notes");

        Reply readNote = reader.callTool("notes", session, "read_note", "1");
        assertThat(readNote.error().path("data").path("outcome").asText()).isEqualTo("AGENT_TOOL_NOT_ALLOWED");
        assertThat(NOTES.callsTo("read_note")).isZero();

        Reply mail = new McpTestClient(port, null, token).request("mail", null, "initialize", MAPPER.createObjectNode());
        assertThat(mail.status()).isEqualTo(403);
        assertThat(mail.error().path("data").path("outcome").asText()).isEqualTo("AGENT_SERVER_NOT_ALLOWED");
        assertThat(MAIL.listCalls() + MAIL.callsTo("send_email")).isZero();

        int before = NOTES.callsTo("search_notes");
        for (int i = 0; i < 3; i++) {
            assertThat(reader.callTool("notes", session, "search_notes", "q" + i).error().isMissingNode()).isTrue();
        }
        Reply fourth = reader.callTool("notes", session, "search_notes", "q4");
        assertThat(fourth.error().path("data").path("outcome").asText()).isEqualTo("RATE_LIMITED");
        assertThat(NOTES.callsTo("search_notes") - before).isEqualTo(3);

        JsonNode refused = MAPPER.readTree(get("/admin/audit?agent=reader&decision=AGENT_REFUSED", ADMIN).body());
        assertThat(refused.path("content").size()).isEqualTo(3);
        JsonNode allowed = MAPPER.readTree(get("/admin/audit?agent=reader&decision=CALL_ALLOWED", ADMIN).body());
        assertThat(allowed.path("content").get(0).path("agentSession").asText()).startsWith("reader:");
        assertThat(NOTES.lastAuthorizationHeader()).as("the agent's token never reaches the server").isNull();
    }

    @Test
    void aSessionWorksOnlyForTheAgentThatOpenedIt() throws Exception {
        McpTestClient owner = new McpTestClient(port, null, createAgent("{\"name\":\"owner-bot\",\"servers\":[\"*\"]}"));
        McpTestClient intruder = new McpTestClient(port, null, createAgent("{\"name\":\"intruder-bot\",\"servers\":[\"*\"]}"));
        String session = owner.initialize("notes");
        owner.listTools("notes", session);
        int calls = NOTES.callsTo("search_notes");

        Reply ride = intruder.callTool("notes", session, "search_notes", "secrets");
        assertThat(ride.status()).isEqualTo(403);
        assertThat(ride.error().path("data").path("outcome").asText()).isEqualTo("SESSION_NOT_YOURS");
        Reply madeUp = intruder.callTool("notes", "made-up-session", "search_notes", "secrets");
        assertThat(madeUp.status()).isEqualTo(404);
        assertThat(NOTES.callsTo("search_notes")).isEqualTo(calls);

        assertThat(owner.callTool("notes", session, "search_notes", "mine").error().isMissingNode()).isTrue();
    }

    @Test
    void twoAgentsSendingTheSameSessionHeaderGetSeparateSessions() throws Exception {
        McpTestClient first = new McpTestClient(port, "shared", createAgent("{\"name\":\"first-bot\",\"servers\":[\"*\"]}"));
        McpTestClient second = new McpTestClient(port, "shared", createAgent("{\"name\":\"second-bot\",\"servers\":[\"*\"]}"));
        String one = first.initialize("notes");
        first.listTools("notes", one);
        first.callTool("notes", one, "search_notes", "a");
        String two = second.initialize("notes");
        second.listTools("notes", two);
        second.callTool("notes", two, "search_notes", "b");
        assertThat(MAPPER.readTree(get("/admin/audit?agent=first-bot&decision=CALL_ALLOWED", ADMIN).body())
                .path("content").get(0).path("agentSession").asText()).isEqualTo("first-bot:shared");
        assertThat(MAPPER.readTree(get("/admin/audit?agent=second-bot&decision=CALL_ALLOWED", ADMIN).body())
                .path("content").get(0).path("agentSession").asText()).isEqualTo("second-bot:shared");
    }

    @Test
    void aDisabledAgentOrAReplacedTokenStopsWorkingAtOnce() throws Exception {
        String token = createAgent("{\"name\":\"temp-bot\",\"servers\":[\"notes\"]}");
        assertThat(new McpTestClient(port, null, token).initialize("notes")).isNotNull();

        assertThat(call("POST", "/admin/agents/temp-bot/disable", ADMIN, null).statusCode()).isEqualTo(200);
        assertThat(statusOfInitialize(token)).isEqualTo(401);
        assertThat(call("POST", "/admin/agents/temp-bot/enable", ADMIN, null).statusCode()).isEqualTo(200);
        assertThat(statusOfInitialize(token)).isEqualTo(200);

        String fresh = MAPPER.readTree(call("POST", "/admin/agents/temp-bot/token", ADMIN, null).body()).path("token").asText();
        assertThat(fresh).startsWith("tga_").isNotEqualTo(token);
        assertThat(statusOfInitialize(token)).isEqualTo(401);
        assertThat(statusOfInitialize(fresh)).isEqualTo(200);
    }

    @Test
    void viewersReadAgentsButOnlyAdminsChangeThemAndTokensAreNeverListed() throws Exception {
        String viewer = MAPPER.readTree(call("POST", "/admin/accounts", ADMIN,
                "{\"username\":\"agent-viewer\",\"role\":\"VIEWER\"}").body()).path("token").asText();
        String token = createAgent("{\"name\":\"listed-bot\",\"servers\":[\"notes\"],\"owner\":\"agent-viewer\"}");

        HttpResponse<String> list = get("/admin/agents", viewer);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).contains("listed-bot").contains("\"owner\":\"agent-viewer\"").doesNotContain(token);
        assertThat(call("POST", "/admin/agents", viewer, "{\"name\":\"nope-bot\"}").statusCode()).isEqualTo(403);

        assertThat(call("POST", "/admin/agents", ADMIN, "{\"name\":\"orphan-bot\",\"owner\":\"nobody\"}").statusCode())
                .isEqualTo(400);
        assertThat(call("POST", "/admin/agents", ADMIN, "{\"name\":\"odd-bot\",\"tools\":[\"no-slash\"]}").statusCode())
                .isEqualTo(400);
        assertThat(call("POST", "/admin/agents", ADMIN, "{\"name\":\"listed-bot\"}").statusCode()).isEqualTo(409);

        assertThat(call("PUT", "/admin/agents/listed-bot", ADMIN, "{\"servers\":[\"notes\",\"mail\"]}").statusCode())
                .isEqualTo(200);
        assertThat(statusOfInitialize(token, "mail")).isEqualTo(200);
    }

    @Test
    void anAgentCanSignInWithAnOAuthAccessToken() throws Exception {
        HttpResponse<String> created = call("POST", "/admin/agents", ADMIN,
                "{\"name\":\"ci-bot\",\"servers\":[\"notes\"],\"oauthClientId\":\"ci-bot-client\",\"token\":false}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(MAPPER.readTree(created.body()).path("token").isNull()).isTrue();

        String good = ISSUER.token(RESOURCE, Map.of("client_id", "ci-bot-client"));
        McpTestClient ci = new McpTestClient(port, null, good);
        String session = ci.initialize("notes");
        assertThat(ci.callTool("notes", session, "search_notes", "build").error().isMissingNode()).isTrue();
        assertThat(statusOfInitialize(ISSUER.token(RESOURCE, Map.of("azp", "ci-bot-client")))).isEqualTo(200);

        assertThat(statusOfInitialize(ISSUER.token("https://other-service.test", Map.of("client_id", "ci-bot-client"))))
                .as("a token meant for another service").isEqualTo(401);
        assertThat(statusOfInitialize(ISSUER.expiredToken(RESOURCE, Map.of("client_id", "ci-bot-client"))))
                .as("an expired token").isEqualTo(401);
        assertThat(statusOfInitialize(ISSUER.tokenFromAnotherIssuer(RESOURCE, Map.of("client_id", "ci-bot-client"))))
                .as("a token from another issuer").isEqualTo(401);
        assertThat(statusOfInitialize(ISSUER.forgedToken(RESOURCE, Map.of("client_id", "ci-bot-client"))))
                .as("a forged token").isEqualTo(401);
        assertThat(statusOfInitialize(ISSUER.token(RESOURCE, Map.of("client_id", "unknown-client"))))
                .as("a client with no agent account").isEqualTo(401);
    }

    private static int statusOfInitialize(String token) {
        return statusOfInitialize(token, "notes");
    }

    private static int statusOfInitialize(String token, String upstream) {
        var params = MAPPER.createObjectNode();
        params.put("protocolVersion", "2025-06-18");
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "test").put("version", "1");
        return new McpTestClient(port, null, token).request(upstream, null, "initialize", params).status();
    }

    private static java.util.List<String> names(Reply reply) {
        java.util.List<String> names = new java.util.ArrayList<>();
        reply.result().path("tools").forEach(t -> names.add(t.path("name").asText()));
        return names;
    }

    private static String createAgent(String json) throws Exception {
        HttpResponse<String> created = call("POST", "/admin/agents", ADMIN, json);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return MAPPER.readTree(created.body()).path("token").asText();
    }

    private static HttpResponse<String> get(String path, String token) throws Exception {
        return call("GET", path, token, null);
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
}
