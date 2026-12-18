package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.pinning.PinningService;
import io.github.amansingh01.toolgate.pinning.ToolCheck;
import io.github.amansingh01.toolgate.pinning.ToolCheck.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * The request pipeline. Every MCP message from the agent passes through here on its way to the
 * upstream server, and tool listings and tool calls are checked against the pins.
 */
@Service
public class McpGatewayService {

    private final UpstreamClient upstreamClient;
    private final PinningService pinning;
    private final AuditService audit;
    private final ObjectMapper mapper;

    public McpGatewayService(UpstreamClient upstreamClient, PinningService pinning, AuditService audit,
                             ObjectMapper mapper) {
        this.upstreamClient = upstreamClient;
        this.pinning = pinning;
        this.audit = audit;
        this.mapper = mapper;
    }

    public GatewayResult handle(String upstreamName, Upstream upstream, JsonNode message,
                                String sessionId, String protocolVersion) {
        if (message.isArray()) {
            return new GatewayResult(400, null, JsonRpc.error(mapper, null, JsonRpc.INVALID_REQUEST,
                    "JSON-RPC batches are not supported by MCP since protocol version 2025-06-18", null));
        }
        if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").asText())) {
            return new GatewayResult(400, null, JsonRpc.error(mapper, message.get("id"), JsonRpc.INVALID_REQUEST,
                    "Not a JSON-RPC 2.0 message", null));
        }

        if (!JsonRpc.isRequest(message)) {
            return forwardWithoutReply(upstreamName, upstream, message, sessionId, protocolVersion);
        }

        String method = JsonRpc.method(message);
        return switch (method) {
            case "tools/call" -> callTool(upstreamName, upstream, message, sessionId, protocolVersion);
            case "tools/list" -> listTools(upstreamName, upstream, message, sessionId, protocolVersion);
            default -> forward(upstreamName, upstream, message, sessionId, protocolVersion);
        };
    }

    public void closeSession(String upstreamName, Upstream upstream, String sessionId) {
        upstreamClient.delete(upstream, sessionId);
        audit.record(AuditEntry.of(upstreamName, AuditDecision.FORWARDED, "agent closed the session")
                .session(sessionId).rpc("DELETE", null));
    }

    private GatewayResult callTool(String upstreamName, Upstream upstream, JsonNode message,
                                   String sessionId, String protocolVersion) {
        String toolName = message.path("params").path("name").asText(null);
        JsonNode arguments = message.path("params").get("arguments");
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.CALL_ALLOWED, "")
                .session(sessionId).rpc("tools/call", JsonRpc.idText(message)).tool(toolName).arguments(arguments);

        if (toolName == null || toolName.isBlank()) {
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    -32602, "tools/call needs params.name", null));
        }

        ToolCheck check = pinning.checkCall(upstreamName, toolName);
        if (!check.usable()) {
            audit.record(withDecision(base, AuditDecision.CALL_BLOCKED, check.reason()));
            ObjectNode data = mapper.createObjectNode();
            data.put("gateway", "toolgate");
            data.put("tool", toolName);
            data.put("outcome", check.outcome().name());
            data.put("reason", check.reason());
            if (check.pinId() != null) {
                data.put("pinId", check.pinId());
            }
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    JsonRpc.BLOCKED_BY_POLICY, "toolgate blocked this call: " + check.reason(), data));
        }

        long started = System.nanoTime();
        UpstreamResponse response;
        try {
            response = upstreamClient.post(upstream, message, sessionId, protocolVersion);
        } catch (UpstreamException e) {
            return upstreamFailure(base, message, sessionId, e.getMessage());
        }
        long elapsed = millisSince(started);

        Optional<JsonNode> reply = response.responseTo(message);
        if (response.status() >= 400 || reply.isEmpty()) {
            return relayFailure(base, message, sessionId, response, elapsed);
        }
        boolean toolError = reply.get().path("result").path("isError").asBoolean(false);
        audit.record(withDecision(base, AuditDecision.CALL_ALLOWED,
                        toolError ? "matches pin; tool reported an error" : "matches pin")
                .upstreamStatus(response.status()).durationMs(elapsed));
        return new GatewayResult(response.status(), sessionOf(response, sessionId), reply.get());
    }

    private GatewayResult listTools(String upstreamName, Upstream upstream, JsonNode message,
                                    String sessionId, String protocolVersion) {
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.TOOLS_LISTED, "")
                .session(sessionId).rpc("tools/list", JsonRpc.idText(message));
        long started = System.nanoTime();
        UpstreamResponse response;
        try {
            response = upstreamClient.post(upstream, message, sessionId, protocolVersion);
        } catch (UpstreamException e) {
            return upstreamFailure(base, message, sessionId, e.getMessage());
        }
        long elapsed = millisSince(started);

        Optional<JsonNode> reply = response.responseTo(message);
        if (response.status() >= 400 || reply.isEmpty()) {
            return relayFailure(base, message, sessionId, response, elapsed);
        }
        JsonNode tools = reply.get().path("result").path("tools");
        if (!tools.isArray()) {
            return new GatewayResult(response.status(), sessionOf(response, sessionId), reply.get());
        }

        ArrayNode visible = mapper.createArrayNode();
        List<String> hidden = new ArrayList<>();
        for (JsonNode tool : tools) {
            ToolCheck check = pinning.observe(upstreamName, tool);
            recordTransition(base, check);
            if (check.usable()) {
                visible.add(tool);
            } else {
                hidden.add(check.toolName() + " (" + check.outcome().name().toLowerCase() + ")");
            }
        }

        ObjectNode filtered = reply.get().deepCopy();
        ((ObjectNode) filtered.get("result")).set("tools", visible);
        String summary = tools.size() + " tools from upstream, " + visible.size() + " shown"
                + (hidden.isEmpty() ? "" : "; hidden: " + String.join(", ", hidden));
        audit.record(withDecision(base, AuditDecision.TOOLS_LISTED, summary)
                .upstreamStatus(response.status()).durationMs(elapsed));
        return new GatewayResult(response.status(), sessionOf(response, sessionId), filtered);
    }

    /** Records the first moment a tool is pinned, held for approval, or caught changing. */
    private void recordTransition(AuditEntry base, ToolCheck check) {
        AuditDecision decision = switch (check.outcome()) {
            case NEWLY_PINNED -> AuditDecision.TOOL_PINNED;
            case PENDING_APPROVAL -> check.reason().startsWith("first seen") ? AuditDecision.TOOL_PENDING : null;
            case CHANGED -> check.reason().startsWith("definition changed after approval (")
                    ? AuditDecision.TOOL_CHANGED : null;
            default -> null;
        };
        if (decision != null) {
            audit.record(withDecision(base, decision, check.reason()).tool(check.toolName()));
        }
    }

    private GatewayResult forward(String upstreamName, Upstream upstream, JsonNode message,
                                  String sessionId, String protocolVersion) {
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.FORWARDED, "relayed " + JsonRpc.method(message))
                .session(sessionId).rpc(JsonRpc.method(message), JsonRpc.idText(message));
        long started = System.nanoTime();
        UpstreamResponse response;
        try {
            response = upstreamClient.post(upstream, message, sessionId, protocolVersion);
        } catch (UpstreamException e) {
            return upstreamFailure(base, message, sessionId, e.getMessage());
        }
        long elapsed = millisSince(started);
        Optional<JsonNode> reply = response.responseTo(message);
        if (response.status() >= 400 || reply.isEmpty()) {
            return relayFailure(base, message, sessionId, response, elapsed);
        }
        String newSession = sessionOf(response, sessionId);
        audit.record(base.session(newSession).upstreamStatus(response.status()).durationMs(elapsed));
        return new GatewayResult(response.status(), newSession, reply.get());
    }

    private GatewayResult forwardWithoutReply(String upstreamName, Upstream upstream, JsonNode message,
                                              String sessionId, String protocolVersion) {
        String kind = message.has("method") ? JsonRpc.method(message) : "response";
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.FORWARDED, "relayed " + kind)
                .session(sessionId).rpc(kind, JsonRpc.idText(message));
        try {
            UpstreamResponse response = upstreamClient.post(upstream, message, sessionId, protocolVersion);
            audit.record(base.upstreamStatus(response.status()));
            int status = response.status() >= 400 ? response.status() : 202;
            return new GatewayResult(status, sessionOf(response, sessionId), null);
        } catch (UpstreamException e) {
            audit.record(withDecision(base, AuditDecision.UPSTREAM_ERROR, e.getMessage()));
            return new GatewayResult(502, sessionId, null);
        }
    }

    private GatewayResult upstreamFailure(AuditEntry base, JsonNode message, String sessionId, String reason) {
        audit.record(withDecision(base, AuditDecision.UPSTREAM_ERROR, reason));
        return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"), JsonRpc.UPSTREAM_ERROR,
                "toolgate could not reach the upstream MCP server", null));
    }

    /**
     * Relays an upstream HTTP error as-is. A 404 matters in particular: it tells the agent its
     * session expired and it should initialize again.
     */
    private GatewayResult relayFailure(AuditEntry base, JsonNode message, String sessionId,
                                       UpstreamResponse response, long elapsed) {
        audit.record(withDecision(base, AuditDecision.UPSTREAM_ERROR,
                "upstream answered HTTP " + response.status() + " without a usable reply")
                .upstreamStatus(response.status()).durationMs(elapsed));
        JsonNode body = response.messages().isEmpty()
                ? JsonRpc.error(mapper, message.get("id"), JsonRpc.UPSTREAM_ERROR,
                        "upstream MCP server answered HTTP " + response.status(), null)
                : response.messages().getFirst();
        int status = response.status() >= 400 ? response.status() : 200;
        return new GatewayResult(status, sessionId, body);
    }

    private static AuditEntry withDecision(AuditEntry base, AuditDecision decision, String reason) {
        return new AuditEntry(base.upstream(), base.sessionId(), base.method(), base.rpcId(), base.toolName(),
                decision, reason, base.arguments(), base.upstreamStatus(), base.durationMs());
    }

    private static String sessionOf(UpstreamResponse response, String fallback) {
        return response.sessionId() != null ? response.sessionId() : fallback;
    }

    private static long millisSince(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
