package io.github.amansingh01.toolgate.secrets;

import java.security.SecureRandom;
import java.util.List;
import java.util.function.Predicate;

/**
 * Makes a decoy that looks like the real credential: same vendor prefix, same length, same
 * separators, and the same kind of character (upper case, lower case or digit) in every position.
 * A decoy for {@code sk_live_51Hx...} is another {@code sk_live_51...}-shaped string, so an
 * attacker who steals it has no way to tell it apart from the real key until it fails.
 */
public final class DecoyGenerator {

    /** Prefixes that have no separator of their own, so the generic rule below would miss them. */
    private static final List<String> KNOWN_PREFIXES = List.of("AKIA", "ASIA", "AIza", "SG.", "eyJ");

    /** Below this many random characters a decoy could collide with ordinary text. */
    static final int MIN_RANDOM_CHARS = 12;

    private static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijklmnopqrstuvwxyz";
    private static final String DIGITS = "0123456789";
    private static final int MAX_ATTEMPTS = 20;

    private final SecureRandom random;

    public DecoyGenerator() {
        this(new SecureRandom());
    }

    DecoyGenerator(SecureRandom random) {
        this.random = random;
    }

    /**
     * Returns a decoy for {@code real}. {@code taken} says whether a candidate is already in use
     * (another secret's decoy), so every decoy stays unique.
     */
    public String decoyFor(String real, Predicate<String> taken) {
        if (real == null || real.isBlank()) {
            throw new IllegalArgumentException("The secret value is empty");
        }
        if (real.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("The secret value contains whitespace; store the bare token");
        }
        String prefix = prefixOf(real);
        long randomChars = real.substring(prefix.length()).chars().filter(Character::isLetterOrDigit).count();
        if (randomChars < MIN_RANDOM_CHARS) {
            throw new IllegalArgumentException("The secret value is too short to hide behind a decoy (needs at least "
                    + MIN_RANDOM_CHARS + " letters or digits after its prefix)");
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String candidate = prefix + reshape(real.substring(prefix.length()));
            if (!candidate.equals(real) && !taken.test(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique decoy");
    }

    /**
     * The part of a token that names its vendor and type, kept as-is in the decoy: a known prefix,
     * or everything up to the last {@code _} or {@code -} in the first 12 characters
     * ({@code ghp_}, {@code sk_live_}, {@code github_pat_}, {@code xoxb-}).
     */
    static String prefixOf(String real) {
        for (String known : KNOWN_PREFIXES) {
            if (real.startsWith(known)) {
                return known;
            }
        }
        int window = Math.min(real.length(), 12);
        int end = -1;
        for (int i = 0; i < window; i++) {
            char c = real.charAt(i);
            if (c == '_' || c == '-') {
                end = i;
            }
        }
        return end < 0 ? "" : real.substring(0, end + 1);
    }

    private String reshape(String body) {
        StringBuilder out = new StringBuilder(body.length());
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                out.append(UPPER.charAt(random.nextInt(UPPER.length())));
            } else if (c >= 'a' && c <= 'z') {
                out.append(LOWER.charAt(random.nextInt(LOWER.length())));
            } else if (c >= '0' && c <= '9') {
                out.append(DIGITS.charAt(random.nextInt(DIGITS.length())));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
