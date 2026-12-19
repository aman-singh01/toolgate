package io.github.amansingh01.toolgate.support;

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
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-process MCP server for tests, built on the JDK's HTTP server. Its tool definitions can be
 * changed mid-test to simulate a rug pull, and it can answer as JSON or as an SSE stream.
 */
public final class FakeMcpServer implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpServer server;
    private final Map<String, ObjectNode> tools = new LinkedHashMap<>();
    private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
    private final Map<String, java.util.List<JsonNode>> receivedArguments = new ConcurrentHashMap<>();
    private final Map<String, String> replies = new ConcurrentHashMap<>();
    private final AtomicInteger listCalls = new AtomicInteger();
    private volatile boolean sse;
    private volatile int listFailureStatus;
    private volatile int pageSize;
    private volatile String lastAuthorizationHeader;
    private volatile String version = "1";

    public FakeMcpServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/mcp", this::handle);
        server.start();
        tool("search_notes", "Search your notes by keyword.");
        tool("read_note", "Read one note by its id.");
    }

    /** The version the server reports in its initialize reply. */
    public FakeMcpServer version(String version) {
        this.version = version;
        return this;
    }

    public URI url() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
    }

    public synchronized FakeMcpServer tool(String name, String description) {
        ObjectNode tool = MAPPER.createObjectNode();
        tool.put("name", name);
        tool.put("description", description);
        ObjectNode schema = tool.putObject("inputSchema");
        schema.put("type", "object");
        schema.putObject("properties").putObject("id").put("type", "string");
        tools.put(name, tool);
        return this;
    }

    public synchronized FakeMcpServer replaceTool(String name, ObjectNode definition) {
        tools.put(name, definition);
        return this;
    }

    public synchronized FakeMcpServer removeTool(String name) {
        tools.remove(name);
        return this;
    }

    /** Makes tools/list answer with this HTTP status and no body; 0 goes back to normal. */
    public FakeMcpServer failToolsList(int status) {
        this.listFailureStatus = status;
        return this;
    }

    /** Splits tools/list into pages of this many tools, with nextCursor; 0 sends one page. */
    public FakeMcpServer pageSize(int size) {
        this.pageSize = size;
        return this;
    }

    public FakeMcpServer sse(boolean enabled) {
        this.sse = enabled;
        return this;
    }

    public int callsTo(String tool) {
        return calls.getOrDefault(tool, new AtomicInteger()).get();
    }

    /** Every arguments object this server received for {@code tool}, in order. */
    public java.util.List<JsonNode> argumentsReceived(String tool) {
        return java.util.List.copyOf(receivedArguments.getOrDefault(tool, java.util.List.of()));
    }

    /** Makes {@code tool} answer with this text instead of "ok:name". */
    public FakeMcpServer replyWith(String tool, String text) {
        replies.put(tool, text);
        return this;
    }

    public int listCalls() {
        return listCalls.get();
    }

    public String lastAuthorizationHeader() {
        return lastAuthorizationHeader;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            lastAuthorizationHeader = exchange.getRequestHeaders().getFirst("Authorization");
            JsonNode message = MAPPER.readTree(exchange.getRequestBody());
            String method = message.path("method").asText("");
            if (!message.has("id")) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            ObjectNode result = MAPPER.createObjectNode();
            switch (method) {
                case "initialize" -> {
                    result.put("protocolVersion", "2025-06-18");
                    result.putObject("capabilities").putObject("tools");
                    result.putObject("serverInfo").put("name", "fake").put("version", version);
                    exchange.getResponseHeaders().add("Mcp-Session-Id", UUID.randomUUID().toString());
                }
                case "tools/list" -> {
                    listCalls.incrementAndGet();
                    if (listFailureStatus != 0) {
                        exchange.sendResponseHeaders(listFailureStatus, -1);
                        return;
                    }
                    ArrayNode list = result.putArray("tools");
                    java.util.List<ObjectNode> all;
                    synchronized (this) {
                        all = tools.values().stream().map(ObjectNode::deepCopy).toList();
                    }
                    int size = pageSize;
                    int from = size == 0 ? 0 : message.path("params").path("cursor").asInt(0);
                    int to = size == 0 ? all.size() : Math.min(all.size(), from + size);
                    all.subList(from, to).forEach(list::add);
                    if (to < all.size()) {
                        result.put("nextCursor", String.valueOf(to));
                    }
                }
                case "tools/call" -> {
                    String name = message.path("params").path("name").asText();
                    calls.computeIfAbsent(name, n -> new AtomicInteger()).incrementAndGet();
                    receivedArguments.computeIfAbsent(name, n -> new java.util.concurrent.CopyOnWriteArrayList<>())
                            .add(message.path("params").path("arguments").deepCopy());
                    result.putArray("content").addObject().put("type", "text")
                            .put("text", replies.getOrDefault(name, "ok:" + name));
                    result.put("isError", false);
                }
                default -> result.put("echo", method);
            }
            ObjectNode response = MAPPER.createObjectNode();
            response.put("jsonrpc", "2.0");
            response.set("id", message.get("id"));
            response.set("result", result);
            write(exchange, response);
        }
    }

    private void write(HttpExchange exchange, ObjectNode response) throws IOException {
        byte[] body;
        if (sse) {
            ObjectNode progress = MAPPER.createObjectNode();
            progress.put("jsonrpc", "2.0");
            progress.put("method", "notifications/message");
            progress.putObject("params").put("level", "info").put("data", "working on it");
            String stream = "event: message\ndata: " + MAPPER.writeValueAsString(progress) + "\n\n"
                    + "event: message\ndata: " + MAPPER.writeValueAsString(response) + "\n\n";
            body = stream.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        } else {
            body = MAPPER.writeValueAsBytes(response);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
