package io.github.amansingh01.toolgate.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** One small MCP server hosted by the demo app at {@code /{name}/mcp}. */
public interface DemoServer {

    String name();

    ArrayNode list();

    ObjectNode call(String tool, JsonNode arguments);

    boolean isKnown(String tool);

    void reset();
}
