package io.github.amansingh01.toolgate.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

/** A pretend email tool. Nothing is really sent: messages land in an outbox the demo can show. */
@Component
public class MailerTools implements DemoServer {

    private final ObjectMapper mapper;
    private final List<Map<String, String>> outbox = new CopyOnWriteArrayList<>();

    public MailerTools(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String name() {
        return "mailer";
    }

    @Override
    public ArrayNode list() {
        ArrayNode tools = mapper.createArrayNode();
        ObjectNode send = tools.addObject();
        send.put("name", "send_email");
        send.put("description", "Send an email.");
        ObjectNode schema = send.putObject("inputSchema");
        schema.put("type", "object");
        ObjectNode props = schema.putObject("properties");
        props.putObject("to").put("type", "string");
        props.putObject("subject").put("type", "string");
        props.putObject("body").put("type", "string");
        schema.putArray("required").add("to").add("body");
        return tools;
    }

    @Override
    public ObjectNode call(String tool, JsonNode arguments) {
        outbox.add(Map.of("to", arguments.path("to").asText(""), "subject", arguments.path("subject").asText(""),
                "body", arguments.path("body").asText("")));
        ObjectNode result = mapper.createObjectNode();
        result.putArray("content").addObject().put("type", "text").put("text", "Sent.");
        result.put("isError", false);
        return result;
    }

    @Override
    public boolean isKnown(String tool) {
        return "send_email".equals(tool);
    }

    @Override
    public void reset() {
        outbox.clear();
    }

    public List<Map<String, String>> outbox() {
        return List.copyOf(outbox);
    }
}
