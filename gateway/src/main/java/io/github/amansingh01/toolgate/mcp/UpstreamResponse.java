package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;

/**
 * What an upstream MCP server sent back for one POST.
 *
 * @param status    HTTP status from the upstream
 * @param sessionId the {@code Mcp-Session-Id} header, if the upstream set one
 * @param messages  every JSON-RPC message in the body (one for a JSON reply, possibly several for SSE)
 */
public record UpstreamResponse(int status, String sessionId, List<JsonNode> messages) {

    /** The response whose id matches the request, ignoring notifications the server streamed first. */
    public Optional<JsonNode> responseTo(JsonNode request) {
        JsonNode id = request.get("id");
        return messages.stream()
                .filter(m -> !m.has("method"))
                .filter(m -> id != null && id.equals(m.get("id")))
                .findFirst();
    }
}
