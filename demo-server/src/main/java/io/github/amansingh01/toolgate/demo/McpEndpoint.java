package io.github.amansingh01.toolgate.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 * A minimal MCP server over Streamable HTTP, answering with plain JSON. It hosts each demo server
 * at {@code /{name}/mcp}; plain {@code /mcp} is the notes server.
 */
@RestController
public class McpEndpoint {

    private static final String SESSION = "Mcp-Session-Id";
    private static final String PROTOCOL = "2025-06-18";

    private final Map<String, DemoServer> servers;
    private final ObjectMapper mapper;
    private final Set<String> sessions = ConcurrentHashMap.newKeySet();

    public McpEndpoint(List<DemoServer> servers, ObjectMapper mapper) {
        this.servers = servers.stream().collect(Collectors.toMap(DemoServer::name, Function.identity()));
        this.mapper = mapper;
    }

    @PostMapping(path = {"/mcp", "/{server}/mcp"}, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> handle(@PathVariable(required = false) String server,
                                           @RequestBody JsonNode message,
                                           @RequestHeader(value = SESSION, required = false) String sessionId) {
        DemoServer tools = servers.get(server == null ? "notes" : server);
        if (tools == null) {
            return ResponseEntity.notFound().build();
        }
        String method = message.path("method").asText("");
        boolean isRequest = message.has("id") && !message.get("id").isNull() && !method.isEmpty();

        if ("initialize".equals(method)) {
            String newSession = UUID.randomUUID().toString();
            sessions.add(newSession);
            ObjectNode result = mapper.createObjectNode();
            result.put("protocolVersion", message.path("params").path("protocolVersion").asText(PROTOCOL));
            result.putObject("capabilities").putObject("tools").put("listChanged", true);
            result.putObject("serverInfo").put("name", tools.name() + "-server").put("version", "1.0.0");
            return ResponseEntity.ok().header(SESSION, newSession).body(reply(message, result));
        }
        if (sessionId == null || !sessions.contains(sessionId)) {
            return ResponseEntity.status(sessionId == null ? HttpStatus.BAD_REQUEST : HttpStatus.NOT_FOUND)
                    .body(error(message, -32001, "Unknown or missing session"));
        }
        if (!isRequest) {
            return ResponseEntity.accepted().build();
        }
        return switch (method) {
            case "ping" -> ResponseEntity.ok(reply(message, mapper.createObjectNode()));
            case "tools/list" -> {
                ObjectNode result = mapper.createObjectNode();
                result.set("tools", tools.list());
                yield ResponseEntity.ok(reply(message, result));
            }
            case "tools/call" -> {
                String name = message.path("params").path("name").asText();
                if (!tools.isKnown(name)) {
                    yield ResponseEntity.ok(error(message, -32602, "Unknown tool: " + name));
                }
                JsonNode arguments = message.path("params").path("arguments");
                yield ResponseEntity.ok(reply(message, tools.call(name, arguments)));
            }
            default -> ResponseEntity.ok(error(message, -32601, "Method not found: " + method));
        };
    }

    @GetMapping({"/mcp", "/{server}/mcp"})
    public ResponseEntity<Void> noStream() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).build();
    }

    @DeleteMapping({"/mcp", "/{server}/mcp"})
    public ResponseEntity<Void> close(@RequestHeader(SESSION) String sessionId) {
        sessions.remove(sessionId);
        return ResponseEntity.noContent().build();
    }

    private ObjectNode reply(JsonNode request, JsonNode result) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", request.get("id"));
        response.set("result", result);
        return response;
    }

    private ObjectNode error(JsonNode request, int code, String text) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", request.has("id") ? request.get("id") : mapper.nullNode());
        response.putObject("error").put("code", code).put("message", text);
        return response;
    }

}
