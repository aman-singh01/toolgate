package io.github.amansingh01.toolgate.provenance;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.KnownArgument;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Decides whether a call is one of those a label rule leaves alone. The arguments come from a model
 * that an attacker may be steering, so a label is dropped only when the whole call is understood:
 *
 * <ul>
 *   <li>every argument that has listed values is there, as text, and exactly equal to one of them;</li>
 *   <li>the call has no argument the rule doesn't name, since the server might read it as another
 *       way to choose what to open;</li>
 *   <li>the arguments that may hold anything hold a plain value that can't climb out of the listed
 *       place: no {@code ..}, backslash, percent-encoding, colon, leading slash or tilde, or control character.</li>
 * </ul>
 *
 * <p>Anything else keeps the label. The cost of a wrong guess here is a leak; the cost of keeping
 * the label is one question to a person.
 */
final class LabelException {

    private static final Pattern PLAIN = Pattern.compile("(?![/~])(?!.*\\.\\.)[\\p{L}\\p{M}\\p{N} ._/@+,()\\[\\]=#-]*");

    private LabelException() {
    }

    static boolean covers(List<KnownArgument> unless, JsonNode arguments) {
        if (unless.isEmpty() || arguments == null || !arguments.isObject()) {
            return false;
        }
        for (KnownArgument known : unless) {
            if (!known.values().isEmpty()) {
                JsonNode value = arguments.get(known.argument());
                if (value == null || !value.isTextual() || !known.values().contains(value.textValue())) {
                    return false;
                }
            }
        }
        for (Map.Entry<String, JsonNode> sent : arguments.properties()) {
            KnownArgument known = unless.stream().filter(a -> a.argument().equals(sent.getKey())).findFirst().orElse(null);
            if (known == null || (known.values().isEmpty() && !plain(sent.getValue()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean plain(JsonNode value) {
        return value.isBoolean() || value.isNumber() || (value.isTextual() && PLAIN.matcher(value.textValue()).matches());
    }
}
