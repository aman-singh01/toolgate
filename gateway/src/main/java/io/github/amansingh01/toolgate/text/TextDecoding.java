package io.github.amansingh01.toolgate.text;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The ways a model is usually told to disguise text before sending it: URL encoding, base64 and
 * hex. Shared by the decoy scanner and the provenance checks, so both see through the same tricks.
 */
public final class TextDecoding {

    private static final Pattern BASE64_RUN = Pattern.compile("[A-Za-z0-9+/_-]{16,}={0,2}");
    private static final Pattern HEX_RUN = Pattern.compile("(?:[0-9a-fA-F]{2}){12,}");

    private TextDecoding() {
    }

    /** The URL-decoded text, or null if it has nothing to decode or is not valid URL encoding. */
    public static String urlDecode(String text) {
        if (text == null || text.indexOf('%') < 0) {
            return null;
        }
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Every run of base64 (standard or url-safe) in {@code text} that decodes to valid UTF-8. */
    public static List<String> base64Runs(String text) {
        return decodedRuns(text, BASE64_RUN, TextDecoding::base64);
    }

    /** Every run of hex in {@code text} that decodes to valid UTF-8. */
    public static List<String> hexRuns(String text) {
        return decodedRuns(text, HEX_RUN, TextDecoding::hex);
    }

    private interface Decoder {
        byte[] decode(String run);
    }

    private static List<String> decodedRuns(String text, Pattern pattern, Decoder decoder) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            byte[] bytes = decoder.decode(m.group());
            if (bytes != null) {
                String decoded = utf8(bytes);
                if (decoded != null) {
                    out.add(decoded);
                }
            }
        }
        return out;
    }

    private static byte[] base64(String run) {
        String body = run.replace("=", "");
        int padding = (4 - body.length() % 4) % 4;
        if (padding == 3) {
            return null;
        }
        String padded = body + "=".repeat(padding);
        try {
            if (body.indexOf('-') >= 0 || body.indexOf('_') >= 0) {
                return Base64.getUrlDecoder().decode(padded);
            }
            return Base64.getDecoder().decode(padded);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] hex(String run) {
        try {
            return HexFormat.of().parseHex(run);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
