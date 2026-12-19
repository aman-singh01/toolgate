package io.github.amansingh01.toolgate.secrets;

import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Wraps data keys with toolgate's own master key (AES-256-GCM). To rotate, make the new key
 * {@code master-key} and list the old one in {@code previous-master-keys} on every instance, ask
 * toolgate to rotate ({@code POST /admin/secrets/rotate}), then drop the old key. Each key is known
 * by the first eight bytes of its SHA-256, never by the key itself.
 */
public class LocalKeyProvider implements KeyProvider {

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final String currentId;
    private final Map<String, SecretKey> keys = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public LocalKeyProvider(ToolgateProperties properties) {
        var secrets = properties.secrets();
        if (secrets.masterKey() == null) {
            throw new IllegalStateException("toolgate.secrets.master-key is not set; generate one with: openssl rand -base64 32 "
                    + "(or keep the master key in Vault: toolgate.secrets.provider=VAULT)");
        }
        SecretKey current = parse(secrets.masterKey(), "toolgate.secrets.master-key");
        currentId = id(current);
        keys.put(currentId, current);
        for (String previous : secrets.previousMasterKeys()) {
            SecretKey key = parse(previous, "toolgate.secrets.previous-master-keys");
            keys.putIfAbsent(id(key), key);
        }
    }

    /** Every master key configured, newest first: the legacy (version 1) rows were encrypted with one of them. */
    public List<SecretKey> allKeys() {
        return new ArrayList<>(keys.values());
    }

    @Override
    public String name() {
        return "local";
    }

    @Override
    public String currentKeyRef() {
        return "local:" + currentId;
    }

    @Override
    public String wrap(byte[] dataKey, String context) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(currentId), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(context));
            byte[] sealed = cipher.doFinal(dataKey);
            byte[] out = new byte[nonce.length + sealed.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(sealed, 0, out, nonce.length, sealed.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not wrap a data key", e);
        }
    }

    @Override
    public byte[] unwrap(String wrapped, String keyRef, String context) {
        SecretKey key = keyFor(keyRef);
        byte[] all;
        try {
            all = Base64.getDecoder().decode(wrapped);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("a wrapped data key is not base64");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, NONCE_BYTES));
            cipher.updateAAD(aad(context));
            return cipher.doFinal(all, NONCE_BYTES, all.length - NONCE_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("a data key did not unwrap (wrong key, or the row was tampered with)", e);
        }
    }

    @Override
    public boolean isCurrent(String wrapped, String keyRef) {
        return currentKeyRef().equals(keyRef);
    }

    @Override
    public String rewrap(String wrapped, String keyRef, String context) {
        return wrap(unwrap(wrapped, keyRef, context), context);
    }

    private SecretKey keyFor(String keyRef) {
        if (keyRef == null || !keyRef.startsWith("local:")) {
            throw new IllegalStateException("this secret's data key was wrapped by '" + keyRef
                    + "', not by toolgate's own master key");
        }
        SecretKey key = keys.get(keyRef.substring("local:".length()));
        if (key == null) {
            throw new IllegalStateException("this secret's data key was wrapped with master key " + keyRef
                    + ", which is neither toolgate.secrets.master-key nor one of previous-master-keys");
        }
        return key;
    }

    private static byte[] aad(String context) {
        return ("toolgate-data-key:" + context).getBytes(StandardCharsets.UTF_8);
    }

    static SecretKey parse(String base64, String setting) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(setting + " must be base64 (try: openssl rand -base64 32)");
        }
        if (raw.length != 32) {
            throw new IllegalStateException(setting + " must decode to 32 bytes, got " + raw.length
                    + " (try: openssl rand -base64 32)");
        }
        return new SecretKeySpec(raw, "AES");
    }

    static String id(SecretKey key) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update("toolgate-master-key-id:".getBytes(StandardCharsets.UTF_8));
            byte[] digest = sha.digest(key.getEncoded());
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
