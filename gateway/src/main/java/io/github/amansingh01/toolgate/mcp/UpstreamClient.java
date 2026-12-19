package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Upstream;
import io.github.amansingh01.toolgate.metrics.GatewayMetrics;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Talks to an upstream MCP server over the Streamable HTTP transport, or hands the message to
 * {@link LocalServers} when the upstream is a local server started from a command.
 *
 * <p>The agent's own {@code Authorization} header is never passed on. Upstream credentials come
 * only from toolgate's configuration, so a token meant for toolgate can't leak to a tool server
 * (the MCP spec calls this out as the "token passthrough" anti-pattern).
 */
@Component
public class UpstreamClient {

    static final String SESSION_HEADER = "Mcp-Session-Id";
    static final String PROTOCOL_HEADER = "MCP-Protocol-Version";

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final GatewayMetrics metrics;
    private final LocalServers localServers;

    public UpstreamClient(HttpClient upstreamHttpClient, ObjectMapper mapper, GatewayMetrics metrics,
                          LocalServers localServers) {
        this.localServers = localServers;
        this.http = upstreamHttpClient;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    public UpstreamResponse post(Upstream upstream, JsonNode message, String sessionId, String protocolVersion) {
        if (upstream.isLocal()) {
            long started = System.nanoTime();
            try {
                return localServers.post(upstream, message, sessionId);
            } finally {
                metrics.upstreamTime(System.nanoTime() - started);
            }
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(upstream.url())
                .timeout(upstream.timeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(write(message)));
        if (sessionId != null) {
            request.header(SESSION_HEADER, sessionId);
        }
        if (protocolVersion != null) {
            request.header(PROTOCOL_HEADER, protocolVersion);
        }
        upstream.headers().forEach(request::header);

        long started = System.nanoTime();
        try {
            HttpResponse<InputStream> response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            String upstreamSession = response.headers().firstValue(SESSION_HEADER).orElse(null);
            String contentType = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
            try (InputStream body = response.body()) {
                List<JsonNode> messages;
                if (response.statusCode() == 202 || response.statusCode() == 204) {
                    messages = List.of();
                } else if (contentType.startsWith("text/event-stream")) {
                    messages = readEventStream(body, message);
                } else if (contentType.startsWith("application/json")) {
                    messages = readJson(body);
                } else {
                    messages = List.of();
                }
                return new UpstreamResponse(response.statusCode(), upstreamSession, messages);
            }
        } catch (IOException e) {
            throw new UpstreamException("Could not reach the upstream MCP server", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException("Interrupted while waiting for the upstream MCP server", e);
        } finally {
            metrics.upstreamTime(System.nanoTime() - started);
        }
    }

    public void delete(Upstream upstream, String sessionId) {
        if (upstream.isLocal()) {
            localServers.close(upstream, sessionId);
            return;
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(upstream.url())
                .timeout(upstream.timeout())
                .header(SESSION_HEADER, sessionId)
                .DELETE();
        upstream.headers().forEach(request::header);
        try {
            http.send(request.build(), HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            throw new UpstreamException("Could not reach the upstream MCP server", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException("Interrupted while closing the upstream session", e);
        }
    }

    private List<JsonNode> readJson(InputStream body) throws IOException {
        byte[] bytes = body.readAllBytes();
        if (bytes.length == 0) {
            return List.of();
        }
        JsonNode node = mapper.readTree(bytes);
        List<JsonNode> messages = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(messages::add);
        } else {
            messages.add(node);
        }
        return messages;
    }

    /**
     * Reads an SSE stream until the response to {@code request} arrives. Servers may stream
     * notifications (progress, logs) before the final response; those are collected too.
     */
    private List<JsonNode> readEventStream(InputStream body, JsonNode request) throws IOException {
        List<JsonNode> messages = new ArrayList<>();
        JsonNode requestId = request.get("id");
        BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if (!data.isEmpty()) {
                    JsonNode event = mapper.readTree(data.toString());
                    messages.add(event);
                    data.setLength(0);
                    boolean isFinalResponse = !event.has("method") && requestId != null && requestId.equals(event.get("id"));
                    if (isFinalResponse) {
                        break;
                    }
                }
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                data.append(line.substring(5).stripLeading());
            }
            // "event:", "id:", "retry:" and comment lines are not needed to relay the response.
        }
        if (!data.isEmpty()) {
            messages.add(mapper.readTree(data.toString()));
        }
        return messages;
    }

    private String write(JsonNode message) {
        try {
            return mapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Could not serialise MCP message", e);
        }
    }
}
