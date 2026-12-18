package io.github.amansingh01.toolgate.pinning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Turns an MCP tool definition into a stable SHA-256 fingerprint.
 *
 * <p>Only the fields a model reads or relies on are hashed: name, title, description, input and
 * output schema, and annotations. {@code _meta} and icons are left out because servers may vary
 * them per request without changing what the tool does. Keys are sorted before hashing, so a
 * server that only reorders JSON keys does not trigger a false alarm.
 */
@Component
public class ToolFingerprint {

    static final Set<String> PINNED_FIELDS =
            Set.of("name", "title", "description", "inputSchema", "outputSchema", "annotations");

    private final ObjectMapper mapper;

    public ToolFingerprint(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** The part of the tool definition that gets pinned, in canonical form. */
    public ObjectNode pinnedView(JsonNode tool) {
        ObjectNode view = mapper.createObjectNode();
        PINNED_FIELDS.stream().sorted().forEach(field -> {
            JsonNode value = tool.get(field);
            if (value != null && !value.isNull()) {
                view.set(field, canonical(value));
            }
        });
        return view;
    }

    public String canonicalJson(JsonNode tool) {
        try {
            return mapper.writeValueAsString(pinnedView(tool));
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialise tool definition", e);
        }
    }

    public String hash(JsonNode tool) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson(tool).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** Which pinned fields differ between two tool definitions. */
    public List<String> changedFields(JsonNode before, JsonNode after) {
        ObjectNode a = pinnedView(before);
        ObjectNode b = pinnedView(after);
        List<String> changed = new ArrayList<>();
        PINNED_FIELDS.stream().sorted().forEach(field -> {
            JsonNode x = a.get(field);
            JsonNode y = b.get(field);
            if (x == null ? y != null : !x.equals(y)) {
                changed.add(field);
            }
        });
        return changed;
    }

    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = mapper.createObjectNode();
            List<String> names = new ArrayList<>();
            Iterator<String> it = node.fieldNames();
            it.forEachRemaining(names::add);
            names.sort(String::compareTo);
            for (String name : names) {
                sorted.set(name, canonical(node.get(name)));
            }
            return sorted;
        }
        if (node.isArray()) {
            var array = mapper.createArrayNode();
            node.forEach(element -> array.add(canonical(element)));
            return array;
        }
        return node;
    }
}
