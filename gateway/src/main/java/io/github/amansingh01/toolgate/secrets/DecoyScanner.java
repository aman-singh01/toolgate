package io.github.amansingh01.toolgate.secrets;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds decoys inside a piece of text, including the usual ways an injected instruction tells a
 * model to disguise a key before sending it: base64, hex, URL encoding, reversing it, changing its
 * case, or padding it with invisible characters.
 *
 * <p>Only a {@link Encoding#PLAIN} hit can ever be swapped for the real key. Any other hit is a
 * disguised key, and toolgate treats it as a leak even at the key's own destination.
 */
public final class DecoyScanner {

    public enum Encoding {
        PLAIN("as is"),
        INVISIBLE_CHARACTERS("with invisible characters mixed in"),
        CASE_CHANGED("with its letter case changed"),
        REVERSED("reversed"),
        URL_ENCODED("URL-encoded"),
        BASE64("base64-encoded"),
        HEX("hex-encoded");

        private final String description;

        Encoding(String description) {
            this.description = description;
        }

        public String description() {
            return description;
        }
    }

    public record Hit(String decoy, Encoding encoding) {
    }

    private static final Pattern BASE64_RUN = Pattern.compile("[A-Za-z0-9+/_-]{16,}={0,2}");
    private static final Pattern HEX_RUN = Pattern.compile("(?:[0-9a-fA-F]{2}){12,}");

    private DecoyScanner() {
    }

    /** Every decoy found in {@code text}, once each, with the plainest encoding it was found in. */
    public static List<Hit> scan(String text, Collection<String> decoys) {
        if (text == null || text.isEmpty() || decoys.isEmpty()) {
            return List.of();
        }
        Map<String, Encoding> found = new LinkedHashMap<>();
        for (String decoy : decoys) {
            if (text.contains(decoy)) {
                found.put(decoy, Encoding.PLAIN);
            }
        }

        String visible = stripInvisible(text);
        countIncrease(text, visible, decoys, Encoding.INVISIBLE_CHARACTERS, found, false);
        countIncrease(text, text.toLowerCase(Locale.ROOT), decoys, Encoding.CASE_CHANGED, found, true);
        countIncrease(text, new StringBuilder(text).reverse().toString(), decoys, Encoding.REVERSED, found, false);

        String urlDecoded = urlDecode(text);
        if (urlDecoded != null) {
            countIncrease(text, urlDecoded, decoys, Encoding.URL_ENCODED, found, false);
        }

        for (String source : urlDecoded == null ? List.of(text) : List.of(text, urlDecoded)) {
            for (String decoded : decodedRuns(source, BASE64_RUN, DecoyScanner::base64)) {
                addIfContained(decoded, decoys, Encoding.BASE64, found);
            }
            for (String decoded : decodedRuns(source, HEX_RUN, DecoyScanner::hex)) {
                addIfContained(decoded, decoys, Encoding.HEX, found);
            }
        }

        List<Hit> hits = new ArrayList<>();
        found.forEach((decoy, encoding) -> hits.add(new Hit(decoy, encoding)));
        return hits;
    }

    /**
     * A transform reveals a disguised decoy when the decoy occurs more often after it than in the
     * raw text. Comparing counts keeps a plain decoy from also being reported as, say, URL-encoded.
     */
    private static void countIncrease(String raw, String transformed, Collection<String> decoys, Encoding encoding,
                                      Map<String, Encoding> found, boolean ignoreCase) {
        for (String decoy : decoys) {
            int before = count(raw, decoy);
            int after = count(transformed, ignoreCase ? decoy.toLowerCase(Locale.ROOT) : decoy);
            if (after > before) {
                found.putIfAbsent(decoy, encoding);
            }
        }
    }

    private static void addIfContained(String decoded, Collection<String> decoys, Encoding encoding,
                                       Map<String, Encoding> found) {
        for (String decoy : decoys) {
            if (decoded.contains(decoy)) {
                found.putIfAbsent(decoy, encoding);
            }
        }
    }

    private static int count(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + 1)) {
            count++;
        }
        return count;
    }

    /** Drops zero-width and other format characters and folds look-alike forms (NFKC). */
    static String stripInvisible(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints()
                .filter(cp -> Character.getType(cp) != Character.FORMAT && cp != 0x034F)
                .forEach(out::appendCodePoint);
        return Normalizer.normalize(out, Normalizer.Form.NFKC);
    }

    private static String urlDecode(String text) {
        if (text.indexOf('%') < 0) {
            return null;
        }
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private interface Decoder {
        byte[] decode(String run);
    }

    private static List<String> decodedRuns(String text, Pattern pattern, Decoder decoder) {
        List<String> out = new ArrayList<>();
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
