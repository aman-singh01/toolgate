package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Small helpers for the JSON-RPC 2.0 messages that MCP is built on. */
public final class JsonRpc {

    /** Invalid Request, from the JSON-RPC spec. */
    public static final int INVALID_REQUEST = -32600;
    /** Generic server error range. toolgate uses this one for upstream failures. */
    public static final int UPSTREAM_ERROR = -32002;
    /** A call toolgate refused on purpose. */
    public static final int BLOCKED_BY_POLICY = -32003;
    /** toolgate refused a call because it could not record or check it right now (fails closed). */
    public static final int UNAVAILABLE = -32004;

    private JsonRpc() {
    }

    public static boolean isRequest(JsonNode message) {
        return message.hasNonNull("method") && message.has("id") && !message.get("id").isNull();
    }

    public static boolean isNotification(JsonNode message) {
        return message.hasNonNull("method") && !message.has("id");
    }

    public static String method(JsonNode message) {
        return message.path("method").asText(null);
    }

    /** The id as text, for logging. JSON-RPC ids can be strings or numbers. */
    public static String idText(JsonNode message) {
        JsonNode id = message.get("id");
        return id == null || id.isNull() ? null : id.asText();
    }

    public static ObjectNode error(ObjectMapper mapper, JsonNode id, int code, String message, JsonNode data) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        if (id == null) {
            response.putNull("id");
        } else {
            response.set("id", id);
        }
        ObjectNode error = response.putObject("error");
        error.put("code", code);
        error.put("message", message);
        if (data != null) {
            error.set("data", data);
        }
        return response;
    }
}
