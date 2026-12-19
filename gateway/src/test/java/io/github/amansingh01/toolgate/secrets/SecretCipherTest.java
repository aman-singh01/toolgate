package io.github.amansingh01.toolgate.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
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
        String real = "sk_" + "live" + "_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv";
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
        var sealed = cipher.encrypt("sk_" + "live" + "_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv", "stripe", "payments");
        assertThatThrownBy(() -> cipher.decrypt(sealed, "stripe", "mailer")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt(sealed, "other", "payments")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theWrongMasterKeyCannotDecrypt() {
        var sealed = cipher.encrypt("sk_" + "live" + "_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv", "stripe", "payments");
        var other = new SecretCipher(properties(randomKey()));
        assertThatThrownBy(() -> other.decrypt(sealed, "stripe", "payments")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesAMasterKeyThatIsNot256Bits() {
        String short16 = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> new SecretCipher(properties(short16))).hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> new SecretCipher(properties("not base64 !!"))).hasMessageContaining("base64");
    }

    @Test
    void eachSecretGetsItsOwnDataKeyWrappedByTheMasterKey() {
        var a = cipher.encrypt("value-one-0123456789", "a", "u");
        var b = cipher.encrypt("value-two-0123456789", "b", "u");
        assertThat(a.version()).isEqualTo(SecretCipher.ENVELOPE);
        assertThat(a.keyRef()).startsWith("local:").isEqualTo(b.keyRef());
        assertThat(a.wrappedKey()).isNotEqualTo(b.wrappedKey());
    }

    @Test
    void rotatingTheMasterKeyRewrapsDataKeysAndKeepsValues() {
        String oldKey = randomKey();
        String newKey = randomKey();
        SecretCipher before = new SecretCipher(properties(oldKey));
        var sealed = before.encrypt("sk_" + "live" + "_rotate_me_0123456789", "stripe", "payments");

        SecretCipher during = new SecretCipher(properties(newKey, oldKey));
        assertThat(during.decrypt(sealed, "stripe", "payments")).isEqualTo("sk_" + "live" + "_rotate_me_0123456789");
        assertThat(during.isCurrent(sealed)).isFalse();
        var rotated = during.rotate(sealed, "stripe", "payments");
        assertThat(rotated.keyRef()).isNotEqualTo(sealed.keyRef());
        assertThat(rotated.ciphertext()).as("the value itself is not re-encrypted").isEqualTo(sealed.ciphertext());
        assertThat(during.rotate(rotated, "stripe", "payments")).as("already current").isNull();

        SecretCipher after = new SecretCipher(properties(newKey));
        assertThat(after.decrypt(rotated, "stripe", "payments")).isEqualTo("sk_" + "live" + "_rotate_me_0123456789");
        assertThatThrownBy(() -> after.decrypt(sealed, "stripe", "payments"))
                .as("the old key is gone").isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aWrappedDataKeyMovedToAnotherSecretDoesNotUnwrap() {
        var sealed = cipher.encrypt("sk_" + "live" + "_51HxQe2LkT9aBcDeFgHiJkLmN0pQrStUv", "stripe", "payments");
        var other = cipher.encrypt("something-else-0123456789", "mail", "mailer");
        var swapped = new SecretCipher.Sealed(other.nonce(), other.ciphertext(), SecretCipher.ENVELOPE,
                sealed.wrappedKey(), sealed.keyRef());
        assertThatThrownBy(() -> cipher.decrypt(swapped, "mail", "mailer")).isInstanceOf(IllegalStateException.class);
    }

    private static String randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    private static ToolgateProperties properties(String masterKey, String... previous) {
        return new ToolgateProperties(Map.of(), new Pinning(PinMode.TRUST_ON_FIRST_USE), new Audit(true, 4096, null, 0, 0, null, null),
                null, new Secrets(masterKey, null, null, java.util.List.of(previous), null, null), null, null, null);
    }
}
