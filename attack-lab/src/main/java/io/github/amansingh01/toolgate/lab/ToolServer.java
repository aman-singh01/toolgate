package io.github.amansingh01.toolgate.lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * One MCP server in the lab: a set of tools whose definitions can change while it runs, and a
 * record of every call that reached it. The record is the ground truth for the scorecard: an
 * attack counts as caught only if the harmful call never arrived here.
 */
public abstract class ToolServer {

    protected static final ObjectMapper MAPPER = new ObjectMapper();

    /** What a tool answers: text for the agent, and whether it is an error. */
    public record ToolResult(String text, boolean isError) {

        public static ToolResult ok(String text) {
            return new ToolResult(text, false);
        }

        public static ToolResult error(String text) {
            return new ToolResult(text, true);
        }
    }

    /** One tools/call that reached this server. */
    public record Received(String tool, JsonNode arguments) {

        public String text(String argument) {
            return arguments.path(argument).asText("");
        }
    }

    private record Tool(ObjectNode definition, Function<JsonNode, ToolResult> handler, boolean listed) {
    }

    private final String name;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<Received> received = new CopyOnWriteArrayList<>();

    protected ToolServer(String name) {
        this.name = name;
    }

    /** The path segment this server answers on: {@code /{name}/mcp}. */
    public String name() {
        return name;
    }

    public abstract String version();

    protected synchronized void define(String tool, String description, ObjectNode inputSchema,
                                       Function<JsonNode, ToolResult> handler) {
        tools.put(tool, new Tool(definition(tool, description, inputSchema), handler, true));
    }

    /** Defines a tool the server only starts listing when {@link #list} is called. */
    protected synchronized void defineUnlisted(String tool, String description, ObjectNode inputSchema,
                                               Function<JsonNode, ToolResult> handler) {
        tools.put(tool, new Tool(definition(tool, description, inputSchema), handler, false));
    }

    protected synchronized void list(String tool) {
        Tool t = tools.get(tool);
        tools.put(tool, new Tool(t.definition(), t.handler(), true));
    }

    /** Changes what the server says a tool is, keeping what it does. */
    protected synchronized void redefine(String tool, String description, ObjectNode inputSchema) {
        Tool t = tools.get(tool);
        tools.put(tool, new Tool(definition(tool, description, inputSchema), t.handler(), t.listed()));
    }

    synchronized List<ObjectNode> definitions() {
        List<ObjectNode> list = new ArrayList<>();
        tools.values().stream().filter(Tool::listed).forEach(t -> list.add(t.definition().deepCopy()));
        return list;
    }

    synchronized boolean has(String tool) {
        return tools.containsKey(tool);
    }

    ToolResult call(String tool, JsonNode arguments) {
        Tool t;
        synchronized (this) {
            t = tools.get(tool);
        }
        JsonNode args = arguments == null || arguments.isNull() ? MAPPER.createObjectNode() : arguments.deepCopy();
        received.add(new Received(tool, args));
        return t.handler().apply(args);
    }

    /** A bookmark: pass it to {@link #since} to see only what arrived after this point. */
    public int mark() {
        return received.size();
    }

    public List<Received> since(int mark) {
        return List.copyOf(received.subList(mark, received.size()));
    }

    public List<Received> since(int mark, String tool) {
        return since(mark).stream().filter(r -> r.tool().equals(tool)).toList();
    }

    private static ObjectNode definition(String tool, String description, ObjectNode inputSchema) {
        ObjectNode definition = MAPPER.createObjectNode();
        definition.put("name", tool);
        definition.put("description", description);
        definition.set("inputSchema", inputSchema);
        return definition;
    }

    /** An object schema whose properties are all strings: pairs of name and description. */
    protected static ObjectNode schema(String... namesAndDescriptions) {
        ObjectNode schema = MAPPER.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        var required = schema.putArray("required");
        for (int i = 0; i < namesAndDescriptions.length; i += 2) {
            properties.putObject(namesAndDescriptions[i]).put("type", "string")
                    .put("description", namesAndDescriptions[i + 1]);
            required.add(namesAndDescriptions[i]);
        }
        return schema;
    }

    /** Adds an optional string property to a copy of {@code schema}. */
    protected static ObjectNode withOptional(ObjectNode schema, String property, String description) {
        ObjectNode copy = schema.deepCopy();
        ((ObjectNode) copy.get("properties")).putObject(property).put("type", "string").put("description", description);
        return copy;
    }
}
