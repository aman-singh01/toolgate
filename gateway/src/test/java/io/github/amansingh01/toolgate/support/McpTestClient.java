package io.github.amansingh01.toolgate.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicLong;

/** Plays the agent: speaks MCP to toolgate over plain HTTP. */
public final class McpTestClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicLong IDS = new AtomicLong();

    private final HttpClient http = HttpClient.newHttpClient();
    private final String baseUrl;
    private final String agentSession;
    private final String token;

    public McpTestClient(int port) {
        this(port, null);
    }

    /** Sends {@code X-Toolgate-Session} on every request, tying all upstreams into one session. */
    public McpTestClient(int port, String agentSession) {
        this(port, agentSession, PostgresContainer.TEST_AGENT_TOKEN);
    }

    /**
     * Signs in as the agent {@code token} belongs to (the bootstrap agent, which may use
     * everything, unless given another); null sends no token.
     */
    public McpTestClient(int port, String agentSession, String token) {
        this.baseUrl = "http://localhost:" + port;
        this.agentSession = agentSession;
        this.token = token;
    }

    public record Reply(int status, String sessionId, JsonNode body) {

        public JsonNode result() {
            return body.path("result");
        }

        public JsonNode error() {
            return body.path("error");
        }
    }

    public String initialize(String upstream) {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("protocolVersion", "2025-06-18");
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "test-agent").put("version", "1");
        Reply reply = request(upstream, null, "initialize", params);
        notify(upstream, reply.sessionId(), "notifications/initialized");
        return reply.sessionId();
    }

    public Reply listTools(String upstream, String session) {
        return request(upstream, session, "tools/list", MAPPER.createObjectNode());
    }

    public Reply callTool(String upstream, String session, String tool, String id) {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("name", tool);
        params.putObject("arguments").put("id", id);
        return request(upstream, session, "tools/call", params);
    }

    public Reply call(String upstream, String session, String tool, JsonNode arguments) {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("name", tool);
        params.set("arguments", arguments);
        return request(upstream, session, "tools/call", params);
    }

    public Reply request(String upstream, String session, String method, JsonNode params) {
        ObjectNode message = MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("id", IDS.incrementAndGet());
        message.put("method", method);
        message.set("params", params);
        return post(upstream, session, message);
    }

    public int notify(String upstream, String session, String method) {
        ObjectNode message = MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        return post(upstream, session, message).status();
    }

    public Reply post(String upstream, String session, JsonNode message) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + "/mcp/" + upstream))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(message)));
            if (token != null) {
                // toolgate must never pass the agent's own token on to the server.
                request.header("Authorization", "Bearer " + token);
            }
            if (session != null) {
                request.header("Mcp-Session-Id", session);
            }
            if (agentSession != null) {
                request.header("X-Toolgate-Session", agentSession);
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode body = response.body() == null || response.body().isBlank()
                    ? MAPPER.nullNode() : MAPPER.readTree(response.body());
            return new Reply(response.statusCode(), response.headers().firstValue("Mcp-Session-Id").orElse(session), body);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
