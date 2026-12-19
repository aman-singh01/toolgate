package io.github.amansingh01.toolgate.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DecoyGeneratorTest {

    private final DecoyGenerator generator = new DecoyGenerator();

    @ParameterizedTest
    @CsvSource({
            "sk_" + "live" + "_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv, sk_live_",
            "gh" + "p_aB3dE5fG7hI9jK1lM3nO5pQ7rS9tU1vW3xY5, ghp_",
            "github_" + "pat_11ABCDEFG0123456789_abcdefghijklmnop, github_pat_",
            "xo" + "xb-123456789012-1234567890123-AbCdEfGhIjKlMnOpQrStUvWx, xoxb-",
            "AKIAIOSFODNN7EXAMPLE, AKIA",
            "gl" + "pat-AbCdEfGhIjKlMnOpQrSt, glpat-",
    })
    void keepsTheVendorPrefixLengthAndShape(String real, String prefix) {
        String decoy = generator.decoyFor(real, d -> false);

        assertThat(decoy).startsWith(prefix).hasSameSizeAs(real).isNotEqualTo(real);
        for (int i = 0; i < real.length(); i++) {
            assertThat(kind(decoy.charAt(i))).as("character %d of %s", i, decoy).isEqualTo(kind(real.charAt(i)));
        }
    }

    @Test
    void keepsSeparatorsInPlace() {
        String real = "abcd1234-efgh-5678-ijkl-9012mnop3456";
        String decoy = generator.decoyFor(real, d -> false);
        assertThat(decoy.split("-")).hasSize(5);
        assertThat(decoy.charAt(8)).isEqualTo('-');
    }

    @Test
    void neverReturnsADecoyThatIsAlreadyTaken() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String decoy = generator.decoyFor("sk_" + "test_4eC39HqLyjWDarjtT1zdp7dc", seen::contains);
            assertThat(seen.add(decoy)).isTrue();
        }
    }

    @Test
    void refusesValuesTooShortOrWithWhitespace() {
        assertThatThrownBy(() -> generator.decoyFor("sk_" + "live" + "_abc123", d -> false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too short");
        assertThatThrownBy(() -> generator.decoyFor("Bearer abcdefghijklmnopqrstuvwxyz", d -> false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("whitespace");
        assertThatThrownBy(() -> generator.decoyFor("", d -> false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void findsPrefixes() {
        assertThat(DecoyGenerator.prefixOf("sk-proj-abcdefghijklmnopqrstuvwxyz")).isEqualTo("sk-proj-");
        assertThat(DecoyGenerator.prefixOf("plainrandomtokenwithoutprefix0123")).isEmpty();
        assertThat(DecoyGenerator.prefixOf("AIzaSyA1234567890abcdefghijklmnopqrstu")).isEqualTo("AIza");
    }

    private static int kind(char c) {
        if (Character.isUpperCase(c)) {
            return 1;
        }
        if (Character.isLowerCase(c)) {
            return 2;
        }
        if (Character.isDigit(c)) {
            return 3;
        }
        return c;
    }
}
