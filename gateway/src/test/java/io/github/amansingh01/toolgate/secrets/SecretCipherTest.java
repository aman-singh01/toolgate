package io.github.amansingh01.toolgate.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Admin;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Audit;
import io.github.amansingh01.toolgate.config.ToolgateProperties.PinMode;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Pinning;
import io.github.amansingh01.toolgate.config.ToolgateProperties.Secrets;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SecretCipherTest {

    private final SecretCipher cipher = new SecretCipher(properties(randomKey()));

    @Test
    void roundTripsAndNeverStoresThePlaintext() {
        String real = "sk_" + "live_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv";
        SecretCipher.Sealed sealed = cipher.encrypt(real, "stripe", "payments");

        assertThat(new String(sealed.ciphertext(), StandardCharsets.ISO_8859_1)).doesNotContain("sk_live");
        assertThat(cipher.decrypt(sealed, "stripe", "payments")).isEqualTo(real);
    }

    @Test
    void usesAFreshNonceEveryTime() {
        var a = cipher.encrypt("same-value-0123456789", "a", "u");
        var b = cipher.encrypt("same-value-0123456789", "a", "u");
        assertThat(a.nonce()).isNotEqualTo(b.nonce());
        assertThat(a.ciphertext()).isNotEqualTo(b.ciphertext());
    }

    @Test
    void aCiphertextMovedToAnotherDestinationDoesNotDecrypt() {
        var sealed = cipher.encrypt("sk_" + "live_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv", "stripe", "payments");
        assertThatThrownBy(() -> cipher.decrypt(sealed, "stripe", "mailer")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt(sealed, "other", "payments")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theWrongMasterKeyCannotDecrypt() {
        var sealed = cipher.encrypt("sk_" + "live_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv", "stripe", "payments");
        var other = new SecretCipher(properties(randomKey()));
        assertThatThrownBy(() -> other.decrypt(sealed, "stripe", "payments")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesAMasterKeyThatIsNot256Bits() {
        String short16 = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> new SecretCipher(properties(short16))).hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> new SecretCipher(properties("not base64 !!"))).hasMessageContaining("base64");
    }

    private static String randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    private static ToolgateProperties properties(String masterKey) {
        return new ToolgateProperties(Map.of(), new Pinning(PinMode.TRUST_ON_FIRST_USE), new Audit(true, 4096, null, 0, 0, null, null),
                new Admin("k", null, null), new Secrets(masterKey, null), null, null);
    }
}
