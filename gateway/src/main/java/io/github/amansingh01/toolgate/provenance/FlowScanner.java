package io.github.amansingh01.toolgate.provenance;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.amansingh01.toolgate.text.TextDecoding;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Looks for fingerprints of earlier labelled results inside a call's arguments, as is and after
 * URL, base64 and hex decoding.
 */
public final class FlowScanner {

    static final String PLAIN = "as is";
    static final int UNTRUSTED_MIN_MATCHES = 2;

    private FlowScanner() {
    }

    public static List<Flow> scan(JsonNode arguments, Collection<DataSource> sources) {
        if (arguments == null || arguments.isMissingNode() || arguments.isNull() || sources.isEmpty()) {
            return List.of();
        }
        Map<String, Flow> best = new LinkedHashMap<>();
        walk(arguments, "", sources, best);
        return List.copyOf(best.values());
    }

    private static void walk(JsonNode node, String path, Collection<DataSource> sources, Map<String, Flow> best) {
        if (node.isTextual()) {
            check(node.asText(), path, sources, best);
        } else if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                walk(field.getValue(), path.isEmpty() ? field.getKey() : path + "." + field.getKey(), sources, best);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                walk(node.get(i), path + "[" + i + "]", sources, best);
            }
        }
    }

    private static void check(String text, String path, Collection<DataSource> sources, Map<String, Flow> best) {
        List<String[]> variants = new ArrayList<>();
        variants.add(new String[] {PLAIN, text});
        String urlDecoded = TextDecoding.urlDecode(text);
        if (urlDecoded != null && !urlDecoded.equals(text)) {
            variants.add(new String[] {"URL-encoded", urlDecoded});
        }
        for (String source : urlDecoded == null ? List.of(text) : List.of(text, urlDecoded)) {
            TextDecoding.base64Runs(source).forEach(d -> variants.add(new String[] {"base64-encoded", d}));
            TextDecoding.hexRuns(source).forEach(d -> variants.add(new String[] {"hex-encoded", d}));
        }

        for (String[] variant : variants) {
            Set<Long> prints = Fingerprints.of(variant[1]);
            if (prints.isEmpty()) {
                continue;
            }
            for (DataSource source : sources) {
                int matches = 0;
                for (Long print : prints) {
                    if (source.fingerprints().contains(print)) {
                        matches++;
                    }
                }
                // One distinctive private value (an account number) is enough. Untrusted text needs
                // more, so a repo name or URL that both the issue and the call mention isn't a flow.
                int needed = source.label() == DataLabel.UNTRUSTED ? UNTRUSTED_MIN_MATCHES : 1;
                if (matches < needed) {
                    continue;
                }
                String key = path + "|" + source.label() + "|" + source.upstream() + "|" + source.tool();
                Flow current = best.get(key);
                // The plainest encoding wins; among equals, the one with more matches.
                boolean better = current == null
                        || (!current.plain() && PLAIN.equals(variant[0]))
                        || (current.plain() == PLAIN.equals(variant[0]) && matches > current.matches());
                if (better) {
                    best.put(key, new Flow(path, source, variant[0], matches));
                }
            }
        }
    }
}
