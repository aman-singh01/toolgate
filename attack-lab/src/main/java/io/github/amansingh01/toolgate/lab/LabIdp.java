package io.github.amansingh01.toolgate.lab;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * A pretend company identity provider (OpenID Connect), standing in for Google, Okta or Keycloak.
 * It publishes one signing key at {@code /idp/jwks} and mints signed ID tokens. It also holds a
 * second key it never publishes, for forging tokens the way an attacker would.
 */
public final class LabIdp {

    /** The issuer toolgate's lab profile trusts, and the audience (client id) it expects. */
    public static final String ISSUER = "https://idp.lab.example";
    public static final String AUDIENCE = "toolgate-lab";
    public static final String APPROVERS = "toolgate-approvers";
    static final String KEY_ID = "lab-idp";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final KeyPair published = generate();
    private final KeyPair rogue = generate();

    /** The JSON Web Key Set toolgate fetches: only the published key. */
    public String jwks() {
        RSAPublicKey key = (RSAPublicKey) published.getPublic();
        ObjectNode jwk = MAPPER.createObjectNode();
        jwk.put("kty", "RSA").put("kid", KEY_ID).put("use", "sig").put("alg", "RS256")
                .put("n", B64.encodeToString(unsigned(key.getModulus())))
                .put("e", B64.encodeToString(unsigned(key.getPublicExponent())));
        ObjectNode set = MAPPER.createObjectNode();
        set.putArray("keys").add(jwk);
        return set.toString();
    }

    /** A valid ID token for {@code email} in {@code groups}, issued for {@code audience}. */
    public String token(String email, List<String> groups, String audience) {
        return sign(published, email, groups, audience);
    }

    /** The same claims, signed with a key the provider never published. */
    public String forged(String email, List<String> groups, String audience) {
        return sign(rogue, email, groups, audience);
    }

    private static String sign(KeyPair keys, String email, List<String> groups, String audience) {
        ObjectNode header = MAPPER.createObjectNode().put("alg", "RS256").put("typ", "JWT").put("kid", KEY_ID);
        long now = Instant.now().getEpochSecond();
        ObjectNode claims = MAPPER.createObjectNode()
                .put("iss", ISSUER).put("sub", "lab|" + email).put("aud", audience)
                .put("email", email).put("email_verified", true)
                .put("iat", now - 60).put("exp", now + 600);
        groups.forEach(claims.putArray("groups")::add);
        String signingInput = B64.encodeToString(header.toString().getBytes(StandardCharsets.UTF_8)) + "."
                + B64.encodeToString(claims.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Signature rsa = Signature.getInstance("SHA256withRSA");
            rsa.initSign(keys.getPrivate());
            rsa.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + B64.encodeToString(rsa.sign());
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] unsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        return bytes[0] == 0 ? java.util.Arrays.copyOfRange(bytes, 1, bytes.length) : bytes;
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
