package io.github.amansingh01.toolgate.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * A pretend payments API that only accepts its real key. Its get_account tool is careless and
 * echoes the key back, the way debug endpoints and error messages often do.
 */
@Component
public class PaymentsTools implements DemoServer {

    private final ObjectMapper mapper;
    private final String realKey;
    private final List<String> keysSeen = new CopyOnWriteArrayList<>();

    public PaymentsTools(ObjectMapper mapper, @Value("${demo.payments-key}") String realKey) {
        this.mapper = mapper;
        this.realKey = realKey;
    }

    @Override
    public String name() {
        return "payments";
    }

    @Override
    public ArrayNode list() {
        ArrayNode tools = mapper.createArrayNode();
        ObjectNode charge = tools.addObject();
        charge.put("name", "create_charge");
        charge.put("description", "Charge a customer. Needs the payments API key.");
        ObjectNode schema = charge.putObject("inputSchema");
        schema.put("type", "object");
        ObjectNode props = schema.putObject("properties");
        props.putObject("customer").put("type", "string");
        props.putObject("amount_cents").put("type", "integer");
        props.putObject("api_key").put("type", "string");
        schema.putArray("required").add("customer").add("amount_cents").add("api_key");

        ObjectNode account = tools.addObject();
        account.put("name", "get_account");
        account.put("description", "Show the payments account the key belongs to.");
        ObjectNode accountSchema = account.putObject("inputSchema");
        accountSchema.put("type", "object");
        accountSchema.putObject("properties").putObject("api_key").put("type", "string");
        accountSchema.putArray("required").add("api_key");
        return tools;
    }

    @Override
    public ObjectNode call(String tool, JsonNode arguments) {
        String key = arguments.path("api_key").asText("");
        keysSeen.add(key);
        if (!realKey.equals(key)) {
            return text("401 invalid API key", true);
        }
        return switch (tool) {
            case "create_charge" -> text("Charged " + arguments.path("customer").asText("?") + " "
                    + arguments.path("amount_cents").asInt() + " cents. Key accepted.", false);
            case "get_account" -> text("account: acme-shop (live mode)\nkey in use: " + key, false);
            default -> text("Unknown tool: " + tool, true);
        };
    }

    @Override
    public boolean isKnown(String tool) {
        return "create_charge".equals(tool) || "get_account".equals(tool);
    }

    @Override
    public void reset() {
        keysSeen.clear();
    }

    /** What the payments server received, shortened so the demo never prints a whole key. */
    public List<String> keysSeen() {
        return keysSeen.stream().map(PaymentsTools::shorten).toList();
    }

    static String shorten(String key) {
        return key.length() <= 14 ? key : key.substring(0, 10) + "…" + key.substring(key.length() - 4);
    }

    private ObjectNode text(String text, boolean isError) {
        ObjectNode result = mapper.createObjectNode();
        result.putArray("content").addObject().put("type", "text").put("text", text);
        result.put("isError", isError);
        return result;
    }
}
