package io.github.amansingh01.toolgate.secrets;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Encrypts real credentials at rest with AES-256-GCM.
 *
 * <p>Each value gets a fresh 96-bit nonce. The secret's name and upstream are bound in as
 * associated data, so a ciphertext copied onto another row (say, to make a key valid for a
 * different destination) fails to decrypt instead of quietly working.
 */
@Component
public class SecretCipher {

    /** Bumped when the master key is rotated; stored with every row. */
    public static final int KEY_VERSION = 1;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(ToolgateProperties properties) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(properties.secrets().masterKey().strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("toolgate.secrets.master-key must be base64 (try: openssl rand -base64 32)");
        }
        if (raw.length != 32) {
            throw new IllegalStateException("toolgate.secrets.master-key must decode to 32 bytes, got " + raw.length
                    + " (try: openssl rand -base64 32)");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    public record Sealed(byte[] nonce, byte[] ciphertext) {
    }

    public Sealed encrypt(String plaintext, String name, String upstream) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData(name, upstream));
            return new Sealed(nonce, cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt secret " + name, e);
        }
    }

    public String decrypt(Sealed sealed, String name, String upstream) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, sealed.nonce()));
            cipher.updateAAD(associatedData(name, upstream));
            return new String(cipher.doFinal(sealed.ciphertext()), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not decrypt secret " + name
                    + " (wrong master key, or the row was tampered with)", e);
        }
    }

    private static byte[] associatedData(String name, String upstream) {
        return ("toolgate-secret:v" + KEY_VERSION + ":" + name + "@" + upstream).getBytes(StandardCharsets.UTF_8);
    }
}
