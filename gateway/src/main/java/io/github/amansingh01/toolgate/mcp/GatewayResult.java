package io.github.amansingh01.toolgate.mcp;

import com.fasterxml.jackson.databind.JsonNode;

/** What toolgate sends back to the agent for one POST. A null body means "202 Accepted, no content". */
public record GatewayResult(int status, String sessionId, JsonNode body) {
}
