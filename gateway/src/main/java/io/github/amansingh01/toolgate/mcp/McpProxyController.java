package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.metrics.GatewayMetrics;
import java.util.regex.Pattern;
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

    public McpProxyController(ToolgateProperties properties, McpGatewayService gateway, ObjectMapper mapper,
                              GatewayMetrics metrics) {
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

        long started = System.nanoTime();
        metrics.startRequest();
        GatewayResult result;
        try {
            result = gateway.handle(upstream, target, message, sessionId, protocolVersion,
                    agentSessionKey(upstream, sessionId, agentSession));
        } finally {
            metrics.finishRequest(upstream, message.path("method").asText(null), System.nanoTime() - started);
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
        gateway.closeSession(upstream, target, sessionId);
        return ResponseEntity.noContent().build();
    }

    static String agentSessionKey(String upstream, String mcpSession, String agentSession) {
        if (agentSession != null) {
            return agentSession;
        }
        return "mcp:" + upstream + ":" + (mcpSession == null ? "none" : mcpSession);
    }
}
