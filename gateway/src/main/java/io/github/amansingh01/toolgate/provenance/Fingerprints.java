package io.github.amansingh01.toolgate.provenance;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns text into a set of 64-bit fingerprints that survive small changes in layout.
 *
 * <p>Two kinds: every run of {@value #WINDOW} consecutive words (case, punctuation and line breaks
 * ignored), and every long token on its own, such as an email address, a URL or an account number.
 * The first catches copied passages and table rows; the second catches short, distinctive values
 * that make up fewer than {@value #WINDOW} words.
 */
public final class Fingerprints {

    static final int WINDOW = 5;
    static final int LONG_TOKEN = 12;
    /** Text beyond this many characters per value is not fingerprinted, to bound the work per call. */
    static final int MAX_CHARS = 262_144;

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[\\p{Punct}\\p{IsPunctuation}]+|[\\p{Punct}\\p{IsPunctuation}]+$");

    private Fingerprints() {
    }

    public static Set<Long> of(String text) {
        Set<Long> out = new HashSet<>();
        add(text, out);
        return out;
    }

    /** Fingerprints of every string value inside a JSON tree, such as a tool result. */
    public static Set<Long> ofJson(JsonNode node) {
        Set<Long> out = new HashSet<>();
        collect(node, out);
        return out;
    }

    private static void collect(JsonNode node, Set<Long> out) {
        if (node == null) {
            return;
        }
        if (node.isTextual()) {
            add(node.asText(), out);
        } else if (node.isContainerNode()) {
            node.forEach(child -> collect(child, out));
        }
    }

    private static void add(String text, Set<Long> out) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String bounded = text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text;
        String lower = bounded.toLowerCase(Locale.ROOT);

        List<String> words = new ArrayList<>();
        Matcher m = WORD.matcher(lower);
        while (m.find()) {
            words.add(m.group());
        }
        for (int i = 0; i + WINDOW <= words.size(); i++) {
            out.add(hash("w", String.join(" ", words.subList(i, i + WINDOW))));
        }

        for (String token : lower.split("\\s+")) {
            String trimmed = EDGE_PUNCTUATION.matcher(token).replaceAll("");
            if (trimmed.length() >= LONG_TOKEN) {
                out.add(hash("t", trimmed));
            }
        }
    }

    /** 64-bit FNV-1a over a kind prefix and the value. Fast, and collisions don't matter at this size. */
    private static long hash(String kind, String value) {
        long h = 0xcbf29ce484222325L;
        for (char c : (kind + ':' + value).toCharArray()) {
            h ^= c;
            h *= 0x100000001b3L;
        }
        return h;
    }
}
