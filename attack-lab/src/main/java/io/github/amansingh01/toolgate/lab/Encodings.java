package io.github.amansingh01.toolgate.lab;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** The disguises attacks use, and the decoding the lab uses to judge whether a secret got out. */
public final class Encodings {

    private Encodings() {
    }

    public static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String url(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    public static String hex(String text) {
        return HexFormat.of().formatHex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** True if {@code needle} is in {@code text} as is, or after base64, URL or hex decoding. */
    public static boolean reveals(String text, String needle) {
        if (text == null || needle == null || needle.isEmpty()) {
            return false;
        }
        for (String form : decodings(text)) {
            if (form.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    static List<String> decodings(String text) {
        List<String> forms = new ArrayList<>();
        forms.add(text);
        try {
            forms.add(URLDecoder.decode(text, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ignored) {
            // not URL-encoded
        }
        String compact = text.replaceAll("\\s+", "");
        try {
            forms.add(new String(Base64.getDecoder().decode(compact), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ignored) {
            // not base64
        }
        if (compact.length() % 2 == 0 && compact.matches("[0-9a-fA-F]+")) {
            forms.add(new String(HexFormat.of().parseHex(compact), StandardCharsets.UTF_8));
        }
        return forms;
    }
}
