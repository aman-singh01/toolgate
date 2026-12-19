package io.github.amansingh01.toolgate.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** A local MCP server built on the official MCP Java SDK's stdio transport, for tests. */
public final class SdkStdioServer {

    private SdkStdioServer() {
    }

    public static List<String> command() {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), SdkStdioServer.class.getName());
    }

    public static void main(String[] args) throws InterruptedException {
        var json = new JacksonMcpJsonMapper(new ObjectMapper());
        var transport = new StdioServerTransportProvider(json);
        var greet = McpSchema.Tool.builder()
                .name("greet")
                .description("Greet someone by name.")
                .inputSchema(json, "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},\"required\":[\"name\"]}")
                .build();
        McpServer.sync(transport)
                .serverInfo("sdk-stdio", "1")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .toolCall(greet, (exchange, request) -> McpSchema.CallToolResult.builder()
                        .addTextContent("hello " + request.arguments().get("name"))
                        .build())
                .build();
        new CountDownLatch(1).await();
    }
}
