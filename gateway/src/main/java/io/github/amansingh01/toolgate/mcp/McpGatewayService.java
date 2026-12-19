package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.amansingh01.toolgate.agents.AgentPrincipal;
import io.github.amansingh01.toolgate.agents.CallLimiter;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Found;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Lookup;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Missing;
import io.github.amansingh01.toolgate.mcp.ToolCatalog.Unavailable;
import io.github.amansingh01.toolgate.pinning.PinningService;
import io.github.amansingh01.toolgate.pinning.PinningService.CallVerdict;
import io.github.amansingh01.toolgate.pinning.ServerPinService;
import io.github.amansingh01.toolgate.pinning.ServerPinService.Observed;
import io.github.amansingh01.toolgate.pinning.ToolCheck;
import io.github.amansingh01.toolgate.provenance.ProvenanceService;
import io.github.amansingh01.toolgate.provenance.ProvenanceService.Allowed;
import io.github.amansingh01.toolgate.provenance.ProvenanceService.Gate;
import io.github.amansingh01.toolgate.provenance.ProvenanceService.Held;
import io.github.amansingh01.toolgate.secrets.SecretVault;
import io.github.amansingh01.toolgate.secrets.SecretVault.Leak;
import io.github.amansingh01.toolgate.secrets.SecretVault.Outbound;
import io.github.amansingh01.toolgate.secrets.SecretVault.Scrubbed;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * The request pipeline. Every MCP message from the agent passes through here on its way to the
 * upstream server: tool listings and tool calls are checked against the pins, outbound messages
 * are checked for decoy credentials (swapped for the real key only at their own destination,
 * blocked everywhere else), tool calls are checked against the Rule of Two using what the session
 * has read so far, and replies have real credentials replaced with decoys. Before a call, the
 * tool is also checked against the server's current definition ({@link ToolCatalog}), so a server
 * that changes a tool without the agent listing tools again is still caught.
 */
@Service
public class McpGatewayService {

    private final UpstreamClient upstreamClient;
    private final PinningService pinning;
    private final AuditService audit;
    private final SecretVault vault;
    private final ProvenanceService provenance;
    private final ToolCatalog catalog;
    private final CallLimiter limiter;
    private final ServerPinService serverPins;
    private final boolean recheckOnCall;
    private final ObjectMapper mapper;

    public McpGatewayService(UpstreamClient upstreamClient, PinningService pinning, AuditService audit,
                             SecretVault vault, ProvenanceService provenance, ToolCatalog catalog,
                             CallLimiter limiter, ServerPinService serverPins, ToolgateProperties properties,
                             ObjectMapper mapper) {
        this.limiter = limiter;
        this.serverPins = serverPins;
        this.provenance = provenance;
        this.catalog = catalog;
        this.recheckOnCall = properties.pinning().recheckOnCall();
        this.upstreamClient = upstreamClient;
        this.pinning = pinning;
        this.audit = audit;
        this.vault = vault;
        this.mapper = mapper;
    }

    public GatewayResult handle(String upstreamName, Upstream upstream, JsonNode message,
                                String sessionId, String protocolVersion, String agentSession, AgentPrincipal agent) {
        if (message.isArray()) {
            return new GatewayResult(400, null, JsonRpc.error(mapper, null, JsonRpc.INVALID_REQUEST,
                    "JSON-RPC batches are not supported by MCP since protocol version 2025-06-18", null));
        }
        if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").asText())) {
            return new GatewayResult(400, null, JsonRpc.error(mapper, message.get("id"), JsonRpc.INVALID_REQUEST,
                    "Not a JSON-RPC 2.0 message", null));
        }

        if (!JsonRpc.isRequest(message)) {
            String kind = message.has("method") ? JsonRpc.method(message) : "response";
            Outbound check = vault.inspectMessage(upstreamName, kind, message);
            if (check.blocked()) {
                recordLeak(AuditEntry.of(upstreamName, AuditDecision.LEAK_BLOCKED, "")
                        .session(sessionId).agent(agentSession).agentName(nameOf(agent)).rpc(kind, JsonRpc.idText(message)), check);
                return new GatewayResult(400, sessionId, JsonRpc.error(mapper, null, JsonRpc.BLOCKED_BY_POLICY,
                        LEAK_MESSAGE, null));
            }
            return forwardWithoutReply(upstreamName, upstream, message, sessionId, protocolVersion, agentSession, agent);
        }

        String method = JsonRpc.method(message);
        if (!"tools/call".equals(method)) {
            Outbound check = vault.inspectOutbound(upstreamName, method, null, message.get("params"));
            if (check.blocked()) {
                recordLeak(AuditEntry.of(upstreamName, AuditDecision.LEAK_BLOCKED, "")
                        .session(sessionId).agent(agentSession).agentName(nameOf(agent)).rpc(method, JsonRpc.idText(message)), check);
                return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                        JsonRpc.BLOCKED_BY_POLICY, LEAK_MESSAGE, blockData(null, "CREDENTIAL_LEAK", null)));
            }
        }
        GatewayResult result = switch (method) {
            case "tools/call" -> callTool(upstreamName, upstream, message, sessionId, protocolVersion, agentSession, agent);
            case "tools/list" -> listTools(upstreamName, upstream, message, sessionId, protocolVersion, agentSession, agent);
            default -> forward(upstreamName, upstream, message, sessionId, protocolVersion, agentSession, agent);
        };
        return scrubReply(upstreamName, message, result, agentSession, agent);
    }

    /** What the agent is told. It does not say "decoy": the agent may be reading for an attacker. */
    static final String LEAK_MESSAGE =
            "toolgate blocked this call: it carries a protected credential outside the place it may be used";

    /** Replaces real secrets in a reply with their decoys, and records that it happened. */
    private GatewayResult scrubReply(String upstreamName, JsonNode request, GatewayResult result,
                                     String agentSession, AgentPrincipal agent) {
        if (result.body() == null) {
            return result;
        }
        Scrubbed scrubbed = vault.scrubInbound(result.body());
        if (scrubbed.redacted().isEmpty()) {
            return result;
        }
        String tool = "tools/call".equals(JsonRpc.method(request))
                ? request.path("params").path("name").asText(null) : null;
        audit.record(AuditEntry.of(upstreamName, AuditDecision.SECRET_REDACTED,
                        "reply contained the real value of " + quoted(scrubbed.redacted())
                                + "; replaced with the decoy before the agent saw it")
                .session(result.sessionId()).agent(agentSession).agentName(nameOf(agent)).rpc(JsonRpc.method(request), JsonRpc.idText(request)).tool(tool));
        return new GatewayResult(result.status(), result.sessionId(), scrubbed.body());
    }

    private void recordLeak(AuditEntry base, Outbound check) {
        String reason = "possible exfiltration: " + check.leaks().stream().map(Leak::describe)
                .collect(Collectors.joining("; "));
        audit.record(withDecision(base, AuditDecision.LEAK_BLOCKED, reason));
    }

    private ObjectNode blockData(String toolName, String outcome, String reason) {
        ObjectNode data = mapper.createObjectNode();
        data.put("gateway", "toolgate");
        if (toolName != null) {
            data.put("tool", toolName);
        }
        data.put("outcome", outcome);
        if (reason != null) {
            data.put("reason", reason);
        }
        return data;
    }

    private static String quoted(java.util.Collection<String> names) {
        return names.stream().sorted().map(n -> "'" + n + "'").collect(Collectors.joining(", "));
    }

    public void closeSession(String upstreamName, Upstream upstream, String sessionId) {
        upstreamClient.delete(upstream, sessionId);
        audit.record(AuditEntry.of(upstreamName, AuditDecision.FORWARDED, "agent closed the session")
                .session(sessionId).rpc("DELETE", null));
    }

    private GatewayResult callTool(String upstreamName, Upstream upstream, JsonNode message,
                                   String sessionId, String protocolVersion, String agentSession, AgentPrincipal agent) {
        String toolName = message.path("params").path("name").asText(null);
        JsonNode arguments = message.path("params").get("arguments");
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.CALL_ALLOWED, "")
                .session(sessionId).agent(agentSession).agentName(nameOf(agent)).rpc("tools/call", JsonRpc.idText(message)).tool(toolName).arguments(arguments);

        if (toolName == null || toolName.isBlank()) {
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    -32602, "tools/call needs params.name", null));
        }

        // Per-agent rules: the tools this agent may call, and how often.
        if (agent != null && !agent.rules().allowsTool(upstreamName, toolName)) {
            return refuse(base, message, sessionId, toolName, "AGENT_TOOL_NOT_ALLOWED",
                    "agent '" + agent.name() + "' may not use " + toolName + " on " + upstreamName);
        }
        if (agent != null && !limiter.allow(agent)) {
            return refuse(base, message, sessionId, toolName, "RATE_LIMITED",
                    "agent '" + agent.name() + "' has used its " + agent.rules().callsPerMinute()
                            + " tool calls for this minute; try again in the next minute");
        }

        // Server version pinning: a server reporting a version nobody approved has all its tools held.
        Optional<String> serverHeld = upstream.pinVersion() ? serverPins.heldReason(upstreamName) : Optional.empty();
        if (serverHeld.isPresent()) {
            audit.record(withDecision(base, AuditDecision.CALL_BLOCKED, serverHeld.get()));
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    JsonRpc.BLOCKED_BY_POLICY, "toolgate blocked this call: " + serverHeld.get(),
                    blockData(toolName, SERVER_VERSION_CHANGED, serverHeld.get())));
        }

        ToolCheck check;
        if (recheckOnCall) {
            // The tool as the server describes it now, not as the agent last listed it.
            Lookup current = catalog.lookup(upstreamName, upstream, toolName, sessionId, protocolVersion);
            if (current instanceof Unavailable unavailable) {
                return recheckFailure(base, message, sessionId, unavailable);
            }
            if (current instanceof Missing) {
                ToolCheck stored = pinning.checkCall(upstreamName, toolName);
                check = stored.outcome() == ToolCheck.Outcome.UNKNOWN ? stored
                        : new ToolCheck(upstreamName, toolName, ToolCheck.Outcome.REMOVED, stored.pinId(),
                                "the server no longer lists this tool, so toolgate can't check what it is now");
            } else {
                ToolCatalog.CurrentTool tool = ((Found) current).tool();
                CallVerdict verdict = pinning.checkCall(upstreamName, toolName, tool.definition(), tool.hash());
                if (verdict.detected() != null) {
                    recordTransition(base, verdict.detected());
                }
                check = verdict.check();
            }
        } else {
            check = pinning.checkCall(upstreamName, toolName);
        }
        if (!check.usable()) {
            audit.record(withDecision(base, AuditDecision.CALL_BLOCKED, check.reason()));
            ObjectNode data = blockData(toolName, check.outcome().name(), check.reason());
            if (check.pinId() != null) {
                data.put("pinId", check.pinId());
            }
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    JsonRpc.BLOCKED_BY_POLICY, "toolgate blocked this call: " + check.reason(), data));
        }

        // Decoys: swapped for the real key at their own destination, a leak anywhere else.
        Outbound secrets = vault.inspectOutbound(upstreamName, "tools/call", toolName, message.get("params"));
        if (secrets.blocked()) {
            recordLeak(base, secrets);
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    JsonRpc.BLOCKED_BY_POLICY, LEAK_MESSAGE, blockData(toolName, "CREDENTIAL_LEAK", null)));
        }

        // Provenance: hold the call for a person if it would complete the Rule of Two.
        Gate gate = provenance.beforeCall(agentSession, nameOf(agent), agent == null ? null : agent.owner(), upstreamName,
                toolName, arguments);
        if (gate instanceof Held held) {
            audit.record(withDecision(base, AuditDecision.RULE_OF_TWO_HELD, held.reason()));
            ObjectNode data = blockData(toolName, held.outcome(), held.reason());
            data.put("approvalId", held.approvalId());
            return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                    JsonRpc.BLOCKED_BY_POLICY, "toolgate blocked this call: " + held.reason(), data));
        }
        Allowed allowed = (Allowed) gate;
        if (allowed.wouldHold() != null) {
            audit.record(withDecision(base, AuditDecision.RULE_OF_TWO_WOULD_HOLD,
                    "monitor mode, let through: " + allowed.wouldHold()));
        }

        JsonNode outgoing = message;
        if (!secrets.swapped().isEmpty()) {
            ObjectNode copy = message.deepCopy();
            copy.set("params", secrets.params());
            outgoing = copy;
        }

        long started = System.nanoTime();
        UpstreamResponse response;
        try {
            response = upstreamClient.post(upstream, outgoing, sessionId, protocolVersion);
        } catch (UpstreamException e) {
            return upstreamFailure(base, message, sessionId, e.getMessage());
        }
        long elapsed = millisSince(started);
        noticeListChanged(upstreamName, response);

        Optional<JsonNode> reply = response.responseTo(message);
        if (response.status() >= 400 || reply.isEmpty()) {
            return relayFailure(base, message, sessionId, response, elapsed);
        }
        boolean toolError = reply.get().path("result").path("isError").asBoolean(false);
        String reason = toolError ? "matches pin; tool reported an error" : "matches pin";
        if (!secrets.swapped().isEmpty()) {
            reason += "; swapped in the real value of " + quoted(secrets.swapped());
        }
        if (allowed.note() != null) {
            reason += "; " + allowed.note();
        }
        provenance.afterResult(allowed.ticket(), upstreamName, toolName, reply.get().path("result"));
        audit.record(withDecision(base, AuditDecision.CALL_ALLOWED, reason).actor(allowed.approvedBy())
                .upstreamStatus(response.status()).durationMs(elapsed));
        return new GatewayResult(response.status(), sessionOf(response, sessionId), reply.get());
    }

    private GatewayResult listTools(String upstreamName, Upstream upstream, JsonNode message,
                                    String sessionId, String protocolVersion, String agentSession, AgentPrincipal agent) {
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.TOOLS_LISTED, "")
                .session(sessionId).agent(agentSession).agentName(nameOf(agent)).rpc("tools/list", JsonRpc.idText(message));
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
        boolean wholeList = !message.path("params").hasNonNull("cursor")
                && !reply.get().path("result").hasNonNull("nextCursor");
        if (wholeList) {
            catalog.replace(upstreamName, tools);
        }

        ArrayNode visible = mapper.createArrayNode();
        List<String> hidden = new ArrayList<>();
        Optional<String> serverHeld = upstream.pinVersion() ? serverPins.heldReason(upstreamName) : Optional.empty();
        for (JsonNode tool : tools) {
            if (serverHeld.isPresent()) {
                hidden.add(tool.path("name").asText() + " (server version not approved)");
                continue;
            }
            ToolCheck check = pinning.observe(upstreamName, tool);
            recordTransition(base, check);
            if (check.usable() && agent != null && !agent.rules().allowsTool(upstreamName, check.toolName())) {
                hidden.add(check.toolName() + " (not allowed for agent '" + agent.name() + "')");
            } else if (check.usable()) {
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
            case QUARANTINED -> check.reason().startsWith("first seen") ? AuditDecision.TOOL_QUARANTINED : null;
            case CHANGED -> check.reason().startsWith("definition changed after approval (")
                    ? AuditDecision.TOOL_CHANGED : null;
            default -> null;
        };
        if (decision != null) {
            audit.record(withDecision(base, decision, check.reason()).tool(check.toolName()));
        }
    }

    private GatewayResult forward(String upstreamName, Upstream upstream, JsonNode message,
                                  String sessionId, String protocolVersion, String agentSession, AgentPrincipal agent) {
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.FORWARDED, "relayed " + JsonRpc.method(message))
                .session(sessionId).agent(agentSession).agentName(nameOf(agent)).rpc(JsonRpc.method(message), JsonRpc.idText(message));
        long started = System.nanoTime();
        UpstreamResponse response;
        try {
            response = upstreamClient.post(upstream, message, sessionId, protocolVersion);
        } catch (UpstreamException e) {
            return upstreamFailure(base, message, sessionId, e.getMessage());
        }
        long elapsed = millisSince(started);
        noticeListChanged(upstreamName, response);
        Optional<JsonNode> reply = response.responseTo(message);
        if (response.status() >= 400 || reply.isEmpty()) {
            return relayFailure(base, message, sessionId, response, elapsed);
        }
        String newSession = sessionOf(response, sessionId);
        audit.record(base.session(newSession).upstreamStatus(response.status()).durationMs(elapsed));
        if (upstream.pinVersion() && "initialize".equals(JsonRpc.method(message)) && reply.get().has("result")) {
            noticeServerVersion(upstreamName, reply.get().get("result"), base.session(newSession));
        }
        return new GatewayResult(response.status(), newSession, reply.get());
    }

    private GatewayResult forwardWithoutReply(String upstreamName, Upstream upstream, JsonNode message,
                                              String sessionId, String protocolVersion, String agentSession, AgentPrincipal agent) {
        String kind = message.has("method") ? JsonRpc.method(message) : "response";
        AuditEntry base = AuditEntry.of(upstreamName, AuditDecision.FORWARDED, "relayed " + kind)
                .session(sessionId).agent(agentSession).agentName(nameOf(agent)).rpc(kind, JsonRpc.idText(message));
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

    static final String SERVER_VERSION_CHANGED = "SERVER_VERSION_CHANGED";

    /** Records the version a pinned server reports as a session opens, and any change from the approved one. */
    private void noticeServerVersion(String upstreamName, JsonNode result, AuditEntry base) {
        Observed observed = serverPins.observe(upstreamName, result);
        switch (observed.transition()) {
            case PINNED -> audit.record(withDecision(base, AuditDecision.FORWARDED,
                    "server version " + observed.reportedVersion() + " pinned on trust"));
            case CHANGED -> audit.record(withDecision(base, AuditDecision.SERVER_VERSION_CHANGED,
                    "server now reports version " + observed.reportedVersion() + "; approved version is "
                            + observed.approvedVersion() + "; its tools are held until an admin approves the update"));
            case RESTORED -> audit.record(withDecision(base, AuditDecision.SERVER_VERSION_RESTORED,
                    "server reports the approved version " + observed.approvedVersion() + " again"));
            case NONE -> {
            }
        }
    }

    /** A server that says its tool list changed gets its list fetched again before the next call. */
    private void noticeListChanged(String upstreamName, UpstreamResponse response) {
        for (JsonNode m : response.messages()) {
            if ("notifications/tools/list_changed".equals(JsonRpc.method(m))) {
                catalog.invalidate(upstreamName);
                return;
            }
        }
    }

    /**
     * The server's current tool list couldn't be fetched, so the call can't be checked: refuse it.
     * An HTTP error is relayed with its status, so an agent whose MCP session expired (404) knows
     * to initialize again, as it would if the call itself had been sent.
     */
    private GatewayResult recheckFailure(AuditEntry base, JsonNode message, String sessionId, Unavailable unavailable) {
        audit.record(withDecision(base, AuditDecision.UPSTREAM_ERROR, unavailable.reason())
                .upstreamStatus(unavailable.httpStatus() == 0 ? null : unavailable.httpStatus()));
        if (unavailable.httpStatus() >= 400) {
            JsonNode body = unavailable.upstreamBody() != null ? withId(unavailable.upstreamBody(), message.get("id"))
                    : JsonRpc.error(mapper, message.get("id"), JsonRpc.UPSTREAM_ERROR,
                            "upstream MCP server answered HTTP " + unavailable.httpStatus(), null);
            return new GatewayResult(unavailable.httpStatus(), sessionId, body);
        }
        return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"), JsonRpc.UPSTREAM_ERROR,
                "toolgate could not check this tool with the upstream MCP server, so it did not send the call", null));
    }

    private JsonNode withId(JsonNode body, JsonNode id) {
        if (!body.isObject()) {
            return body;
        }
        ObjectNode copy = body.deepCopy();
        copy.set("id", id == null ? mapper.nullNode() : id);
        return copy;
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

    /** A call this agent's rules don't allow. The agent is told why; the audit log records it. */
    private GatewayResult refuse(AuditEntry base, JsonNode message, String sessionId, String toolName,
                                 String outcome, String reason) {
        audit.record(withDecision(base, AuditDecision.AGENT_REFUSED, reason));
        return new GatewayResult(200, sessionId, JsonRpc.error(mapper, message.get("id"),
                JsonRpc.BLOCKED_BY_POLICY, "toolgate blocked this call: " + reason, blockData(toolName, outcome, reason)));
    }

    static String nameOf(AgentPrincipal agent) {
        return agent == null ? null : agent.name();
    }

    private static AuditEntry withDecision(AuditEntry base, AuditDecision decision, String reason) {
        return base.withDecision(decision, reason);
    }

    private static String sessionOf(UpstreamResponse response, String fallback) {
        return response.sessionId() != null ? response.sessionId() : fallback;
    }

    private static long millisSince(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}
