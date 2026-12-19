package io.github.amansingh01.toolgate.secrets;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Encrypts real credentials at rest with envelope encryption (since v0.4).
 *
 * <p>Each secret gets its own random 256-bit data key, which encrypts the value with AES-256-GCM.
 * The data key is stored only wrapped by the {@link KeyProvider}: toolgate's master key, or a key
 * in Vault that never leaves Vault. Rotating the provider's key re-wraps the data keys and leaves
 * the values and their decoys as they are.
 *
 * <p>The secret's name and upstream are bound in as associated data, both to the value and to the
 * wrapped key, so a ciphertext copied onto another row (say, to make a key valid for a different
 * destination) fails to decrypt instead of quietly working.
 *
 * <p>Rows from before v0.4 ({@link #LEGACY}) were encrypted directly with the master key; they
 * still decrypt with the master key or a previous one, and become envelopes on the next rotation.
 */
@Component
public class SecretCipher {

    /** Encrypted directly with the master key (v0.1 to v0.3). */
    public static final int LEGACY = 1;
    /** Encrypted with its own data key, wrapped by the key provider (v0.4). */
    public static final int ENVELOPE = 2;
    /** Kept for code that still refers to it: the format new secrets get. */
    public static final int KEY_VERSION = ENVELOPE;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** How a value is stored. {@code wrappedKey} and {@code keyRef} are null for {@link #LEGACY} rows. */
    public record Sealed(byte[] nonce, byte[] ciphertext, int version, String wrappedKey, String keyRef) {

        public Sealed(byte[] nonce, byte[] ciphertext) {
            this(nonce, ciphertext, LEGACY, null, null);
        }
    }

    private record CachedKey(byte[] key, long expiresAt) {
    }

    private final KeyProvider provider;
    /** toolgate's own master keys, when configured alongside another provider: for moving rows off them. */
    private final LocalKeyProvider local;
    private final List<SecretKey> legacyKeys;
    private final long cacheNanos;
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentMap<String, CachedKey> dataKeys = new ConcurrentHashMap<>();

    @Autowired
    public SecretCipher(ToolgateProperties properties, KeyProvider provider) {
        this.provider = provider;
        this.cacheNanos = properties.secrets().dataKeyCache().toNanos();
        // Legacy rows and rows wrapped locally need the master key they were made with, whichever
        // provider wraps new keys; that is how secrets move from the master key to Vault.
        this.local = provider instanceof LocalKeyProvider l ? l
                : properties.secrets().masterKey() == null ? null : new LocalKeyProvider(properties);
        this.legacyKeys = local == null ? List.of() : local.allKeys();
    }

    /** With toolgate's own master key as the provider. */
    public SecretCipher(ToolgateProperties properties) {
        this(properties, new LocalKeyProvider(properties));
    }

    public KeyProvider provider() {
        return provider;
    }

    public Sealed encrypt(String plaintext, String name, String upstream) {
        byte[] dataKey = new byte[32];
        random.nextBytes(dataKey);
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] ciphertext = aes(Cipher.ENCRYPT_MODE, new SecretKeySpec(dataKey, "AES"), nonce,
                associatedData(ENVELOPE, name, upstream), plaintext.getBytes(StandardCharsets.UTF_8), name);
        String wrapped = provider.wrap(dataKey, context(name, upstream));
        Arrays.fill(dataKey, (byte) 0);
        return new Sealed(nonce, ciphertext, ENVELOPE, wrapped, provider.currentKeyRef());
    }

    public String decrypt(Sealed sealed, String name, String upstream) {
        if (sealed.version() == LEGACY) {
            for (SecretKey key : legacyKeys) {
                try {
                    return new String(aes(Cipher.DECRYPT_MODE, key, sealed.nonce(), associatedData(LEGACY, name, upstream),
                            sealed.ciphertext(), name), StandardCharsets.UTF_8);
                } catch (IllegalStateException wrongKey) {
                    // try the next one
                }
            }
            throw new IllegalStateException("Could not decrypt secret " + name
                    + " (it predates v0.4 and none of the configured master keys opens it, or the row was tampered with)");
        }
        byte[] dataKey = dataKey(sealed, name, upstream);
        return new String(aes(Cipher.DECRYPT_MODE, new SecretKeySpec(dataKey, "AES"), sealed.nonce(),
                associatedData(ENVELOPE, name, upstream), sealed.ciphertext(), name), StandardCharsets.UTF_8);
    }

    /**
     * The same secret under the provider's newest key, or null if it already is. A legacy row
     * becomes an envelope; an envelope keeps its data key and value and only gets the key re-wrapped.
     */
    public Sealed rotate(Sealed sealed, String name, String upstream) {
        if (sealed.version() == LEGACY || providerFor(sealed.keyRef()) != provider) {
            // Before v0.4, or wrapped by the master key while Vault now holds the key: a new envelope.
            return encrypt(decrypt(sealed, name, upstream), name, upstream);
        }
        if (provider.isCurrent(sealed.wrappedKey(), sealed.keyRef())) {
            return null;
        }
        String rewrapped = provider.rewrap(sealed.wrappedKey(), sealed.keyRef(), context(name, upstream));
        return new Sealed(sealed.nonce(), sealed.ciphertext(), ENVELOPE, rewrapped, provider.currentKeyRef());
    }

    /** Which key a stored secret is under, for the admin API. */
    public String describe(Sealed sealed) {
        if (sealed.version() == LEGACY) {
            return "master key (before v0.4)";
        }
        try {
            return providerFor(sealed.keyRef()).describe(sealed.wrappedKey(), sealed.keyRef());
        } catch (IllegalStateException e) {
            return sealed.keyRef() + " (not available)";
        }
    }

    private KeyProvider providerFor(String keyRef) {
        if (keyRef != null && keyRef.startsWith(provider.name() + ":")) {
            return provider;
        }
        if (keyRef != null && keyRef.startsWith("local:") && local != null) {
            return local;
        }
        throw new IllegalStateException("this secret's data key was wrapped by '" + keyRef + "', which toolgate is not "
                + "set up to use (set the master key it was made with to move it to the current key provider)");
    }

    public boolean isCurrent(Sealed sealed) {
        return sealed.version() == ENVELOPE && provider.currentKeyRef().equals(sealed.keyRef())
                && provider.isCurrent(sealed.wrappedKey(), sealed.keyRef());
    }

    /** Unwrapped data keys are kept for {@code data-key-cache}, so Vault isn't asked on every reload. */
    private byte[] dataKey(Sealed sealed, String name, String upstream) {
        String cacheKey = sealed.keyRef() + "\n" + sealed.wrappedKey() + "\n" + context(name, upstream);
        long now = System.nanoTime();
        CachedKey hit = dataKeys.get(cacheKey);
        if (hit != null && now - hit.expiresAt() < 0) {
            return hit.key();
        }
        byte[] key = providerFor(sealed.keyRef()).unwrap(sealed.wrappedKey(), sealed.keyRef(), context(name, upstream));
        if (cacheNanos > 0) {
            if (dataKeys.size() > 10_000) {
                dataKeys.clear();
            }
            dataKeys.put(cacheKey, new CachedKey(key, now + cacheNanos));
        }
        return key;
    }

    private static byte[] aes(int mode, SecretKey key, byte[] nonce, byte[] aad, byte[] input, String name) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException((mode == Cipher.ENCRYPT_MODE ? "Could not encrypt" : "Could not decrypt")
                    + " secret " + name + (mode == Cipher.DECRYPT_MODE ? " (wrong key, or the row was tampered with)" : ""), e);
        }
    }

    static String context(String name, String upstream) {
        return name + "@" + upstream;
    }

    private static byte[] associatedData(int version, String name, String upstream) {
        return ("toolgate-secret:v" + version + ":" + context(name, upstream)).getBytes(StandardCharsets.UTF_8);
    }

    /** For tests: forget unwrapped data keys. */
    void forgetDataKeys() {
        dataKeys.clear();
    }

    static Duration defaultCache() {
        return Duration.ofMinutes(5);
    }
}
