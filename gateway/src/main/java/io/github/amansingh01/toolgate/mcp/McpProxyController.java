package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.agents.AgentPrincipal;
import io.github.amansingh01.toolgate.agents.SessionBindings;
import io.github.amansingh01.toolgate.audit.AuditDecision;
import io.github.amansingh01.toolgate.audit.AuditEntry;
import io.github.amansingh01.toolgate.audit.AuditService;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.metrics.GatewayMetrics;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The MCP endpoint agents connect to. Each configured upstream gets its own URL,
 * {@code /mcp/{upstream}}, speaking the Streamable HTTP transport.
 */
@RestController
public class McpProxyController {

    /**
     * Ties calls to different upstreams into one agent session for the Rule of Two. MCP gives each
     * server its own session id, so without this header each upstream is its own session.
     */
    public static final String AGENT_SESSION_HEADER = "X-Toolgate-Session";
    private static final Pattern AGENT_SESSION = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");

    private final ToolgateProperties properties;
    private final McpGatewayService gateway;
    private final ObjectMapper mapper;
    private final GatewayMetrics metrics;
    private final SessionBindings bindings;
    private final AuditService audit;

    public McpProxyController(ToolgateProperties properties, McpGatewayService gateway, ObjectMapper mapper,
                              GatewayMetrics metrics, SessionBindings bindings, AuditService audit) {
        this.bindings = bindings;
        this.audit = audit;
        this.properties = properties;
        this.gateway = gateway;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    @PostMapping(path = "/mcp/{upstream}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> post(@PathVariable String upstream,
                                         @RequestBody JsonNode message,
                                         @RequestHeader(value = UpstreamClient.SESSION_HEADER, required = false) String sessionId,
                                         @RequestHeader(value = UpstreamClient.PROTOCOL_HEADER, required = false) String protocolVersion,
                                         @RequestHeader(value = AGENT_SESSION_HEADER, required = false) String agentSession) {
        Upstream target = properties.upstreams().get(upstream);
        if (target == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(JsonRpc.error(mapper, message.get("id"), JsonRpc.INVALID_REQUEST,
                            "toolgate has no upstream called '" + upstream + "'", null));
        }
        if (agentSession != null && !AGENT_SESSION.matcher(agentSession).matches()) {
            return ResponseEntity.badRequest()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(JsonRpc.error(mapper, message.get("id"), JsonRpc.INVALID_REQUEST,
                            AGENT_SESSION_HEADER + " must be 1 to 128 letters, digits or . _ : @ -", null));
        }

        String method = message.path("method").asText(null);
        AgentPrincipal agent = currentAgent();
        if (agent != null) {
            ResponseEntity<JsonNode> refused = checkAgent(agent, upstream, sessionId, method, message);
            if (refused != null) {
                return refused;
            }
        }

        long started = System.nanoTime();
        metrics.startRequest();
        GatewayResult result;
        try {
            result = gateway.handle(upstream, target, message, sessionId, protocolVersion,
                    agentSessionKey(agent, upstream, sessionId, agentSession), agent);
        } finally {
            metrics.finishRequest(upstream, method, System.nanoTime() - started);
        }
        if (agent != null && result.sessionId() != null && !result.sessionId().equals(sessionId)
                && result.status() < 400) {
            // A new MCP session: from now on it works only for the agent that opened it.
            String owner = bindings.bind(upstream, result.sessionId(), agent.name());
            if (!owner.equals(agent.name())) {
                return refusal(agent, upstream, sessionId, method, message, HttpStatus.FORBIDDEN, "SESSION_NOT_YOURS",
                        "the server gave this agent a session id that already belongs to another agent");
            }
        }
        HttpHeaders headers = new HttpHeaders();
        if (result.sessionId() != null) {
            headers.set(UpstreamClient.SESSION_HEADER, result.sessionId());
        }
        if (result.body() == null) {
            return ResponseEntity.status(result.status()).headers(headers).build();
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        return ResponseEntity.status(result.status()).headers(headers).body(result.body());
    }

    /** Server-to-client SSE streams are not offered yet; the spec says to answer 405 in that case. */
    @GetMapping("/mcp/{upstream}")
    public ResponseEntity<Void> stream(@PathVariable String upstream) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST, DELETE").build();
    }

    @DeleteMapping("/mcp/{upstream}")
    public ResponseEntity<Void> close(@PathVariable String upstream,
                                      @RequestHeader(UpstreamClient.SESSION_HEADER) String sessionId) {
        Upstream target = properties.upstreams().get(upstream);
        if (target == null) {
            return ResponseEntity.notFound().build();
        }
        AgentPrincipal agent = currentAgent();
        if (agent != null) {
            ResponseEntity<JsonNode> refused = checkAgent(agent, upstream, sessionId, "DELETE", null);
            if (refused != null) {
                return ResponseEntity.status(refused.getStatusCode()).build();
            }
        }
        gateway.closeSession(upstream, target, sessionId);
        return ResponseEntity.noContent().build();
    }

    static String agentSessionKey(String upstream, String mcpSession, String agentSession) {
        if (agentSession != null) {
            return agentSession;
        }
        return "mcp:" + upstream + ":" + (mcpSession == null ? "none" : mcpSession);
    }

    /**
     * With agent sign-in, every session key starts with the agent's name. Two agents that send the
     * same {@code X-Toolgate-Session} get two separate sessions, so one agent can't use another's
     * approvals or add to its history.
     */
    static String agentSessionKey(AgentPrincipal agent, String upstream, String mcpSession, String agentSession) {
        String key = agentSessionKey(upstream, mcpSession, agentSession);
        return agent == null ? key : agent.name() + ":" + key;
    }

    /** The signed-in agent, or null when agent sign-in is turned off. */
    private static AgentPrincipal currentAgent() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof AgentPrincipal agent ? agent : null;
    }

    /**
     * The agent's rules for this server, and whether the MCP session is its own. Returns the
     * refusal to send, or null if the request may go on.
     */
    private ResponseEntity<JsonNode> checkAgent(AgentPrincipal agent, String upstream, String sessionId, String method,
                                                JsonNode message) {
        if (!agent.rules().allowsServer(upstream)) {
            return refusal(agent, upstream, sessionId, method, message, HttpStatus.FORBIDDEN, "AGENT_SERVER_NOT_ALLOWED",
                    "agent '" + agent.name() + "' may not use the server '" + upstream + "'");
        }
        if (sessionId == null) {
            return null;
        }
        Optional<String> owner = bindings.owner(upstream, sessionId);
        if (owner.isPresent() && !owner.get().equals(agent.name())) {
            return refusal(agent, upstream, sessionId, method, message, HttpStatus.FORBIDDEN, "SESSION_NOT_YOURS",
                    "this MCP session belongs to another agent; open your own with initialize");
        }
        if (owner.isEmpty() && !"initialize".equals(method)) {
            // MCP says an unknown session gets 404, and the client then starts a new one.
            return refusal(agent, upstream, sessionId, method, message, HttpStatus.NOT_FOUND, "UNKNOWN_SESSION",
                    "toolgate does not know this MCP session; send initialize to open a new one");
        }
        return null;
    }

    private ResponseEntity<JsonNode> refusal(AgentPrincipal agent, String upstream, String sessionId, String method,
                                             JsonNode message, HttpStatus status, String outcome, String reason) {
        String tool = message == null ? null : message.path("params").path("name").asText(null);
        audit.record(AuditEntry.of(upstream, AuditDecision.AGENT_REFUSED, reason)
                .session(sessionId).agentName(agent.name())
                .rpc(method, message == null ? null : JsonRpc.idText(message))
                .tool("tools/call".equals(method) ? tool : null));
        var data = mapper.createObjectNode();
        data.put("gateway", "toolgate");
        data.put("outcome", outcome);
        data.put("reason", reason);
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(JsonRpc.error(mapper, message == null ? null : message.get("id"), JsonRpc.BLOCKED_BY_POLICY,
                        "toolgate blocked this request: " + reason, data));
    }
}
