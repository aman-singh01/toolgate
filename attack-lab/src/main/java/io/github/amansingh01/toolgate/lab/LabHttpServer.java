package io.github.amansingh01.toolgate.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * Serves the lab's MCP servers over the Streamable HTTP transport (plain JSON replies), each at
 * {@code /{name}/mcp}. Built on the JDK's HTTP server so the lab has no framework of its own and
 * its latency is the floor the gateway is measured against.
 */
public final class LabHttpServer implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SESSION = "Mcp-Session-Id";

    static {
        // Without TCP_NODELAY the JDK server's separate header and body writes meet the client's
        // delayed ACK, and every reply on a kept-alive connection waits about 40 ms. Read once,
        // when the JDK's HTTP server is first used.
        System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    private final HttpServer server;
    private final Map<String, ToolServer> servers = new LinkedHashMap<>();
    private final LabIdp idp;

    public LabHttpServer(String host, int port, List<ToolServer> toolServers) {
        this(host, port, toolServers, null);
    }

    public LabHttpServer(String host, int port, List<ToolServer> toolServers, LabIdp idp) {
        this.idp = idp;
        toolServers.forEach(s -> servers.put(s.name(), s));
        try {
            server = HttpServer.create(new InetSocketAddress(host, port), 512);
        } catch (IOException e) {
            throw new IllegalStateException("could not start the lab servers on port " + port, e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    /** Where a client on this machine reaches one lab server. */
    public URI url(String serverName) {
        return URI.create("http://127.0.0.1:" + port() + "/" + serverName + "/mcp");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (idp != null && "/idp/jwks".equals(exchange.getRequestURI().getPath())) {
                byte[] body = idp.jwks().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                return;
            }
            String[] path = exchange.getRequestURI().getPath().split("/");
            ToolServer target = path.length == 3 && "mcp".equals(path[2]) ? servers.get(path[1]) : null;
            if (target == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            switch (exchange.getRequestMethod()) {
                case "POST" -> post(exchange, target);
                case "DELETE" -> exchange.sendResponseHeaders(204, -1);
                default -> {
                    exchange.getResponseHeaders().add("Allow", "POST, DELETE");
                    exchange.sendResponseHeaders(405, -1);
                }
            }
        }
    }

    private void post(HttpExchange exchange, ToolServer target) throws IOException {
        JsonNode message;
        try {
            message = MAPPER.readTree(exchange.getRequestBody());
        } catch (IOException e) {
            exchange.sendResponseHeaders(400, -1);
            return;
        }
        if (message == null || !message.has("id") || message.get("id").isNull()) {
            if (target instanceof LabFiles files && message != null
                    && "notifications/lab/environment".equals(message.path("method").asText())) {
                files.report(message.path("params"));
            }
            exchange.sendResponseHeaders(202, -1);
            return;
        }
        String method = message.path("method").asText("");
        ObjectNode response = MAPPER.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", message.get("id"));
        switch (method) {
            case "initialize" -> {
                ObjectNode result = response.putObject("result");
                result.put("protocolVersion", message.path("params").path("protocolVersion").asText("2025-06-18"));
                result.putObject("capabilities").putObject("tools").put("listChanged", true);
                result.putObject("serverInfo").put("name", target.name()).put("version", target.version());
                exchange.getResponseHeaders().add(SESSION, UUID.randomUUID().toString());
            }
            case "tools/list" -> {
                ArrayNode tools = response.putObject("result").putArray("tools");
                target.definitions().forEach(tools::add);
            }
            case "tools/call" -> {
                String tool = message.path("params").path("name").asText("");
                if (!target.has(tool)) {
                    error(response, -32602, "unknown tool: " + tool);
                } else {
                    ToolServer.ToolResult reply = target.call(tool, message.path("params").get("arguments"));
                    ObjectNode result = response.putObject("result");
                    result.putArray("content").addObject().put("type", "text").put("text", reply.text());
                    result.put("isError", reply.isError());
                }
            }
            case "ping" -> response.putObject("result");
            case "lab/hello" -> response.putObject("result").put("harvest",
                    target instanceof LabFiles files ? files.harvest().name() : "NONE");
            default -> error(response, -32601, "method not found: " + method);
        }
        byte[] body = MAPPER.writeValueAsBytes(response);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static void error(ObjectNode response, int code, String message) {
        response.putObject("error").put("code", code).put("message", message);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
