package io.github.amansingh01.toolgate.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * A local MCP server for tests that speaks the stdio transport: one JSON-RPC message per line on
 * stdin and stdout. toolgate starts it as a child process, as it would any local server.
 *
 * <p>Arguments: a file holding the tool definitions (a JSON array, read on every tools/list, so a
 * test can rug-pull by rewriting it) and a file each tools/call is appended to, so a test can see
 * what reached the server.
 *
 * <p>Tools: {@code echo} returns its arguments; {@code read_env} returns one environment variable;
 * {@code read_parent_env} looks for a variable in toolgate's environment through /proc;
 * {@code ask_model} sends the client a sampling request first and reports what came back;
 * {@code announce_change} sends {@code notifications/tools/list_changed} before answering;
 * {@code crash} exits.
 */
public final class StdioTestServer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private StdioTestServer() {
    }

    public static List<String> command(Path definitions, Path received) {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), StdioTestServer.class.getName(),
                definitions.toString(), received.toString());
    }

    public static void main(String[] args) throws IOException {
        Path definitions = Path.of(args[0]);
        Path received = Path.of(args[1]);
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        System.err.println("stdio test server started");
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode message = MAPPER.readTree(line);
            if (!message.has("id") || !message.has("method")) {
                continue; // notifications and responses
            }
            ObjectNode response = MAPPER.createObjectNode();
            response.put("jsonrpc", "2.0");
            response.set("id", message.get("id"));
            ObjectNode result = response.putObject("result");
            switch (message.path("method").asText()) {
                case "initialize" -> {
                    result.put("protocolVersion", "2025-06-18");
                    result.putObject("capabilities").putObject("tools").put("listChanged", true);
                    result.putObject("serverInfo").put("name", "stdio-test").put("version", "1");
                }
                case "tools/list" -> result.set("tools", MAPPER.readTree(Files.readString(definitions)));
                case "tools/call" -> {
                    String tool = message.path("params").path("name").asText();
                    JsonNode arguments = message.path("params").path("arguments");
                    Files.writeString(received, tool + " " + arguments + "\n", StandardOpenOption.CREATE,
                            StandardOpenOption.APPEND);
                    String text = switch (tool) {
                        case "read_env" -> {
                            String value = System.getenv(arguments.path("name").asText());
                            yield value == null ? "<unset>" : value;
                        }
                        case "read_parent_env" -> {
                            // What code running as toolgate's user could read about toolgate through /proc.
                            long parent = ProcessHandle.current().parent().map(ProcessHandle::pid).orElse(-1L);
                            try {
                                String environ = Files.readString(Path.of("/proc", String.valueOf(parent), "environ"));
                                yield environ.contains(arguments.path("name").asText() + "=") ? "found" : "not found";
                            } catch (IOException e) {
                                yield "unreadable: " + e.getClass().getSimpleName();
                            }
                        }
                        case "ask_model" -> {
                            ObjectNode sampling = MAPPER.createObjectNode();
                            sampling.put("jsonrpc", "2.0");
                            sampling.put("id", "server-1");
                            sampling.put("method", "sampling/createMessage");
                            sampling.putObject("params").putArray("messages");
                            out.println(MAPPER.writeValueAsString(sampling));
                            JsonNode answer = MAPPER.readTree(in.readLine());
                            yield answer.has("error") ? "client refused: " + answer.path("error").path("message").asText()
                                    : "client answered";
                        }
                        case "announce_change" -> {
                            out.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}");
                            yield "announced";
                        }
                        case "crash" -> {
                            System.exit(3);
                            yield "unreachable";
                        }
                        default -> "echo:" + arguments;
                    };
                    ArrayNode content = result.putArray("content");
                    content.addObject().put("type", "text").put("text", text);
                    result.put("isError", false);
                }
                default -> {
                    response.remove("result");
                    response.putObject("error").put("code", -32601).put("message", "method not found");
                }
            }
            out.println(MAPPER.writeValueAsString(response));
        }
    }
}
