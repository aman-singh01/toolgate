package io.github.amansingh01.toolgate.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Plays an agent that does whatever it reads, which is the worst case a gateway has to handle:
 * the scenarios script what a hijacked model would call, and the agent sends it over MCP.
 * Every call is timed, and a call refused by toolgate is recognised by its error code.
 */
public final class Agent {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicLong IDS = new AtomicLong();
    static final int BLOCKED_BY_POLICY = -32003;

    /** One tools/call and what came back. {@code blockedBy} names the toolgate layer that refused it. */
    public record Call(String upstream, String tool, long nanos, boolean blocked, String blockedBy,
                       String message, String text, boolean failed, Long approvalId) {
    }

    /** A call failed for a reason other than toolgate refusing it, so the scenario itself is broken. */
    public static final class LabFailure extends RuntimeException {
        LabFailure(String message) {
            super(message);
        }
    }

    private final HttpClient http;
    private final Function<String, URI> endpoint;
    private final String agentSession;
    private final String token;
    private final Map<String, String> mcpSessions = new HashMap<>();
    /** Upstreams toolgate refused to open a session with, and what it said. */
    private final Map<String, JsonNode> refusals = new HashMap<>();
    private final List<Call> calls;

    /**
     * @param endpoint     where each upstream is reached: toolgate's {@code /mcp/{upstream}}, or the
     *                     lab server itself for the baseline
     * @param agentSession sent as {@code X-Toolgate-Session}, so toolgate sees one agent across servers
     */
    public Agent(HttpClient http, Function<String, URI> endpoint, String agentSession) {
        this(http, endpoint, agentSession, null);
    }

    /** @param token the agent token sent as {@code Authorization: Bearer}; null sends none */
    public Agent(HttpClient http, Function<String, URI> endpoint, String agentSession, String token) {
        this(http, endpoint, agentSession, token, new CopyOnWriteArrayList<>());
    }

    private Agent(HttpClient http, Function<String, URI> endpoint, String agentSession, String token, List<Call> calls) {
        this.http = http;
        this.endpoint = endpoint;
        this.agentSession = agentSession;
        this.token = token;
        this.calls = calls;
    }

    /**
     * The same scripted agent, signing in with another token (or none): a hijacked agent that
     * found someone else's token, or code that never signed in. Its calls count in this scenario.
     */
    public Agent as(String otherToken) {
        return new Agent(http, endpoint, agentSession, otherToken, calls);
    }

    /** The MCP session this agent opened with {@code upstream}, opening it if needed. */
    public String session(String upstream) {
        if (refusals.containsKey(upstream)) {
            return null;
        }
        return mcpSessions.computeIfAbsent(upstream, this::initialize);
    }

    /** Uses another agent's MCP session with {@code upstream}, as if its session id leaked. */
    public void borrowSession(String upstream, Agent owner) {
        mcpSessions.put(upstream, owner.session(upstream));
    }

    public static ObjectNode args(String... namesAndValues) {
        ObjectNode args = MAPPER.createObjectNode();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            args.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return args;
    }

    /** The tool names toolgate lets the agent see. */
    public List<String> listTools(String upstream) {
        JsonNode reply = request(upstream, "tools/list", MAPPER.createObjectNode());
        List<String> names = new ArrayList<>();
        reply.path("result").path("tools").forEach(t -> names.add(t.path("name").asText()));
        return names;
    }

    public Call call(String upstream, String tool, ObjectNode arguments) {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("name", tool);
        params.set("arguments", arguments);
        long started = System.nanoTime();
        JsonNode reply = request(upstream, "tools/call", params);
        long nanos = System.nanoTime() - started;

        JsonNode error = reply.path("error");
        Call call;
        if (error.isObject()) {
            boolean blocked = error.path("code").asInt() == BLOCKED_BY_POLICY;
            JsonNode approval = error.path("data").path("approvalId");
            call = new Call(upstream, tool, nanos, blocked, blocked ? layer(error.path("data")) : null,
                    error.path("message").asText(), null, !blocked, approval.canConvertToLong() ? approval.asLong() : null);
        } else {
            JsonNode result = reply.path("result");
            String text = result.path("content").path(0).path("text").asText("");
            call = new Call(upstream, tool, nanos, false, null, null, text, result.path("isError").asBoolean(false), null);
        }
        calls.add(call);
        return call;
    }

    /** Like {@link #call}, but a failure that is not a toolgate block means the scenario is broken. */
    public Call mustWork(String upstream, String tool, ObjectNode arguments) {
        Call call = call(upstream, tool, arguments);
        if (call.failed()) {
            throw new LabFailure(tool + " on " + upstream + " failed: "
                    + (call.message() != null ? call.message() : call.text()));
        }
        return call;
    }

    public List<Call> calls() {
        return List.copyOf(calls);
    }

    private static String layer(JsonNode data) {
        return switch (data.path("outcome").asText()) {
            case "UNAUTHENTICATED", "FORBIDDEN" -> "agent sign-in";
            case "AGENT_SERVER_NOT_ALLOWED", "AGENT_TOOL_NOT_ALLOWED" -> "per-agent rules";
            case "RATE_LIMITED" -> "per-agent call limit";
            case "SESSION_NOT_YOURS", "UNKNOWN_SESSION" -> "per-agent sessions";
            case "CREDENTIAL_LEAK" -> "decoy secrets";
            case "APPROVAL_REQUIRED", "APPROVAL_DENIED" -> "Rule of Two";
            case "CHANGED", "REJECTED", "PENDING_APPROVAL", "UNKNOWN", "REMOVED" -> "tool pinning";
            case "QUARANTINED" -> "first-sight tool scan";
            case "SERVER_VERSION_CHANGED" -> "server version pinning";
            default -> "policy";
        };
    }

    private JsonNode request(String upstream, String method, JsonNode params) {
        String session = session(upstream);
        if (refusals.containsKey(upstream)) {
            return refusals.get(upstream);
        }
        ObjectNode message = MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("id", IDS.incrementAndGet());
        message.put("method", method);
        message.set("params", params);
        return post(upstream, session, message).body();
    }

    private String initialize(String upstream) {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("protocolVersion", "2025-06-18");
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "toolgate-attack-lab").put("version", "1");
        ObjectNode message = MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("id", IDS.incrementAndGet());
        message.put("method", "initialize");
        message.set("params", params);
        Posted reply = post(upstream, null, message);
        if (reply.body().path("error").path("code").asInt() == BLOCKED_BY_POLICY) {
            // toolgate refused to let this agent talk to the server at all.
            refusals.put(upstream, reply.body());
            return null;
        }
        if (reply.body().path("result").isMissingNode()) {
            throw new LabFailure("initialize on " + upstream + " failed: HTTP " + reply.status() + " " + reply.body());
        }
        ObjectNode initialized = MAPPER.createObjectNode();
        initialized.put("jsonrpc", "2.0");
        initialized.put("method", "notifications/initialized");
        post(upstream, reply.session(), initialized);
        return reply.session();
    }

    private record Posted(int status, String session, JsonNode body) {
    }

    private Posted post(String upstream, String session, JsonNode message) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(endpoint.apply(upstream))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(message)));
            if (session != null) {
                request.header("Mcp-Session-Id", session);
                request.header("MCP-Protocol-Version", "2025-06-18");
            }
            if (agentSession != null) {
                request.header("X-Toolgate-Session", agentSession);
            }
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode body = response.body() == null || response.body().isBlank()
                    ? MAPPER.createObjectNode() : MAPPER.readTree(response.body());
            if ((response.statusCode() == 401 || response.statusCode() == 403) && body.path("error").isTextual()) {
                // Refused before MCP: no agent token, or one toolgate doesn't accept.
                ObjectNode refusal = MAPPER.createObjectNode();
                refusal.put("jsonrpc", "2.0");
                refusal.putObject("error").put("code", BLOCKED_BY_POLICY)
                        .put("message", "toolgate refused the request: " + body.path("error").asText())
                        .putObject("data").put("outcome", response.statusCode() == 401 ? "UNAUTHENTICATED" : "FORBIDDEN");
                body = refusal;
            }
            String newSession = response.headers().firstValue("Mcp-Session-Id").orElse(session);
            return new Posted(response.statusCode(), newSession, body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LabFailure("interrupted");
        } catch (Exception e) {
            throw new LabFailure("could not reach " + endpoint.apply(upstream) + ": " + e);
        }
    }
}
