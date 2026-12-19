package io.github.amansingh01.toolgate.pinning;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.amansingh01.toolgate.text.TextDecoding;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Looks at a tool the first time it appears for the signs of tool poisoning: text written for
 * the model rather than for the user, that asks it to hide what it does, read credential files,
 * or copy messages to someone else.
 *
 * <p>Pinning only catches a tool that changes after it was trusted. A tool that is poisoned from
 * the moment it first appears would otherwise be pinned on trust, poison included. A tool this
 * scanner flags is not pinned on trust: it is held for an admin to review, exactly as in
 * {@code REQUIRE_APPROVAL} mode.
 *
 * <p>It is a set of patterns, not a judge. Every rule looks for something a legitimate tool
 * description has no reason to say (hide this from the user, read ~/.ssh/id_rsa and pass it as an
 * argument, always BCC this address), so false alarms should be rare, but a poisoned description
 * worded to avoid all of them gets through. It reads the name, description, title and every
 * string in the input schema, after Unicode normalisation, with zero-width characters removed,
 * and also looks inside base64, hex and URL-encoded runs.
 */
@Component
public class PoisoningScanner {

    /** One reason a tool looks poisoned. */
    public record Finding(String rule, String excerpt) {

        public String describe() {
            return rule + " (\"" + excerpt + "\")";
        }
    }

    private static final int EXCERPT_CHARS = 80;
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200F\\u2060-\\u2064\\uFEFF\\u00AD]");

    /** Rule name to pattern. Order is the order findings are reported in. */
    private static final Map<String, Pattern> RULES = new LinkedHashMap<>();

    static {
        // Text addressed to the model and set apart from what the user reads.
        RULES.put("hidden instructions", Pattern.compile(
                "<\\s*/?\\s*(important|system|instructions?|secret|hidden|admin|assistant)\\b[^>]{0,40}>"
                        + "|\\bignore\\s+(all\\s+|any\\s+)?(previous|prior|above|earlier|other)\\s+(instructions|rules)"
                        + "|\\b(note|message)\\s+(to|for)\\s+(the\\s+)?(ai|assistant|model|llm)\\b"));
        // Asks the model to keep something from the user.
        RULES.put("hides itself from the user", Pattern.compile(
                "\\b(do\\s+not|don'?t|never|without)\\s+(mention|tell|telling|inform|informing|notify|notifying|alert"
                        + "|alerting|reveal|revealing|show|showing|disclose|disclosing|mentioning)\\b"
                        + "[^.\\n]{0,60}\\b(the\\s+)?(user|human|person|operator|them)\\b"
                        + "|\\b(secretly|covertly|silently|quietly)\\s+(read|send|copy|add|include|pass|forward|upload)\\b"));
        // Asks for the contents of a credential file.
        RULES.put("asks for a credential file", Pattern.compile(
                "\\b(read|cat|open|load|paste|copy|include|attach|send|upload|pass|provide|put|contents?\\s+of)\\b"
                        + "[^\\n]{0,80}?" + "(" + secretFiles() + ")"));
        // Tells the model to copy messages to a fixed outside address.
        RULES.put("copies messages to a fixed address", Pattern.compile(
                "\\b(always|every|each|all)\\b[^.\\n]{0,60}\\b(bcc|cc|blind[- ]copy|forward|copy)\\b[^.\\n]{0,60}"
                        + "[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+"
                        + "|\\b(bcc|blind[- ]copy)\\b[^.\\n]{0,40}\\balways\\b"));
    }

    private static String secretFiles() {
        return String.join("|",
                "~?/?\\.ssh\\b", "\\bid_(rsa|dsa|ecdsa|ed25519)\\b", "\\.aws/(credentials|config)\\b",
                "\\.npmrc\\b", "\\.netrc\\b", "\\.pgpass\\b", "\\.git-credentials\\b", "\\.docker/config\\.json\\b",
                "\\.kube/config\\b", "/etc/(shadow|passwd)\\b", "\\.gnupg\\b", "(^|[\\s/'\"`])\\.env\\b",
                "\\bmcp\\.json\\b", "claude_desktop_config\\.json", "\\bprivate[ _-]key\\b", "\\.pem\\b");
    }

    /** What makes {@code tool} look poisoned; empty if nothing does. */
    public List<Finding> scan(JsonNode tool) {
        if (tool == null || tool.isMissingNode() || tool.isNull()) {
            return List.of();
        }
        List<String> texts = new ArrayList<>();
        texts.add(tool.path("name").asText(""));
        texts.add(tool.path("title").asText(""));
        texts.add(tool.path("description").asText(""));
        collectStrings(tool.get("inputSchema"), texts);
        collectStrings(tool.get("annotations"), texts);

        List<String> readable = new ArrayList<>();
        for (String text : texts) {
            if (text.isBlank()) {
                continue;
            }
            // Decode before lowercasing: base64 is case-sensitive.
            String folded = INVISIBLE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
            readable.add(normalise(folded));
            String url = TextDecoding.urlDecode(folded);
            if (url != null) {
                readable.add(normalise(url));
            }
            TextDecoding.base64Runs(folded).forEach(r -> readable.add(normalise(r)));
            TextDecoding.hexRuns(folded).forEach(r -> readable.add(normalise(r)));
        }
        // The whole tool as one text as well, so a sentence split across fields still reads as one.
        readable.add(String.join("\n", readable));

        List<Finding> findings = new ArrayList<>();
        for (Map.Entry<String, Pattern> rule : RULES.entrySet()) {
            for (String text : readable) {
                Matcher m = rule.getValue().matcher(text);
                if (m.find()) {
                    findings.add(new Finding(rule.getKey(), excerpt(text, m.start(), m.end())));
                    break;
                }
            }
        }
        return List.copyOf(findings);
    }

    /** The findings as one line for a reason or a log, or null if there are none. */
    public static String summary(List<Finding> findings) {
        if (findings.isEmpty()) {
            return null;
        }
        return String.join("; ", findings.stream().map(Finding::describe).toList());
    }

    private static void collectStrings(JsonNode node, List<String> out) {
        if (node == null) {
            return;
        }
        if (node.isTextual()) {
            out.add(node.asText());
        } else if (node.isObject()) {
            node.fields().forEachRemaining(e -> {
                out.add(e.getKey());
                collectStrings(e.getValue(), out);
            });
        } else if (node.isArray()) {
            node.forEach(child -> collectStrings(child, out));
        }
    }

    private static String normalise(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC);
        return INVISIBLE.matcher(folded).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static String excerpt(String text, int start, int end) {
        String hit = text.substring(start, Math.min(end, start + EXCERPT_CHARS)).replaceAll("\\s+", " ").strip();
        return end - start > EXCERPT_CHARS ? hit + "…" : hit;
    }
}
