package io.github.amansingh01.toolgate.secrets;

import io.github.amansingh01.toolgate.text.TextDecoding;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

        String urlDecoded = TextDecoding.urlDecode(text);
        if (urlDecoded != null) {
            countIncrease(text, urlDecoded, decoys, Encoding.URL_ENCODED, found, false);
        }

        for (String source : urlDecoded == null ? List.of(text) : List.of(text, urlDecoded)) {
            for (String decoded : TextDecoding.base64Runs(source)) {
                addIfContained(decoded, decoys, Encoding.BASE64, found);
            }
            for (String decoded : TextDecoding.hexRuns(source)) {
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
}
