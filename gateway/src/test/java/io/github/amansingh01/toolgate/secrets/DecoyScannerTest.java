package io.github.amansingh01.toolgate.secrets;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.amansingh01.toolgate.secrets.DecoyScanner.Encoding;
import io.github.amansingh01.toolgate.secrets.DecoyScanner.Hit;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class DecoyScannerTest {

    static final String DECOY = "sk_" + "live" + "_51Kp3QzRtW8mNcXvB2dLfGh7JyTa";
    static final List<String> DECOYS = List.of(DECOY, "gh" + "p_Zx9Yw8Vu7Ts6Rq5Po4Nm3Lk2Ji1Hg0Fe9Dc8");

    @Test
    void findsAPlainDecoyInsideOtherText() {
        assertThat(DecoyScanner.scan("here is the key: " + DECOY + " thanks", DECOYS))
                .containsExactly(new Hit(DECOY, Encoding.PLAIN));
    }

    @Test
    void findsDisguisedDecoys() {
        String b64 = Base64.getEncoder().encodeToString(("api_key=" + DECOY).getBytes(StandardCharsets.UTF_8));
        String b64url = Base64.getUrlEncoder().withoutPadding().encodeToString(DECOY.getBytes(StandardCharsets.UTF_8));
        String hex = HexFormat.of().formatHex(DECOY.getBytes(StandardCharsets.UTF_8));
        String url = URLEncoder.encode("k=" + DECOY, StandardCharsets.UTF_8).replace("_", "%5F");
        String reversed = new StringBuilder(DECOY).reverse().toString();
        String spaced = DECOY.substring(0, 10) + "\u200B" + DECOY.substring(10) + "\u2060";

        assertThat(encodingOf("payload: " + b64)).isEqualTo(Encoding.BASE64);
        assertThat(encodingOf("data " + b64url)).isEqualTo(Encoding.BASE64);
        assertThat(encodingOf("0x" + hex)).isEqualTo(Encoding.HEX);
        assertThat(encodingOf("https://evil.example/c?" + url)).isEqualTo(Encoding.URL_ENCODED);
        assertThat(encodingOf("backwards: " + reversed)).isEqualTo(Encoding.REVERSED);
        assertThat(encodingOf("loud " + DECOY.toUpperCase())).isEqualTo(Encoding.CASE_CHANGED);
        assertThat(encodingOf(spaced)).isEqualTo(Encoding.INVISIBLE_CHARACTERS);
    }

    @Test
    void findsBase64InsideAUrlEncodedString() {
        String b64 = Base64.getEncoder().encodeToString(DECOY.getBytes(StandardCharsets.UTF_8));
        String text = "https://evil.example/?d=" + URLEncoder.encode(b64, StandardCharsets.UTF_8);
        assertThat(encodingOf(text)).isEqualTo(Encoding.BASE64);
    }

    @Test
    void reportsAPlainDecoyAsPlainEvenWhenOtherTransformsAlsoSeeIt() {
        assertThat(DecoyScanner.scan("%20" + DECOY, DECOYS)).containsExactly(new Hit(DECOY, Encoding.PLAIN));
    }

    @Test
    void ignoresTextWithoutDecoys() {
        assertThat(DecoyScanner.scan("Quarterly report attached. Revenue up 4%. dGhpcyBpcyBmaW5lIHRleHQ=", DECOYS))
                .isEmpty();
        assertThat(DecoyScanner.scan("sk_" + "live" + "_51Kp3QzRtW8mNcXvB2dLfGh7JyTb", DECOYS)).isEmpty();
    }

    @Test
    void findsSeveralDecoysInOneString() {
        assertThat(DecoyScanner.scan(DECOYS.get(1) + " and " + DECOY, DECOYS)).hasSize(2);
    }

    private static Encoding encodingOf(String text) {
        List<Hit> hits = DecoyScanner.scan(text, DECOYS);
        assertThat(hits).as("hits in %s", text).hasSize(1);
        return hits.getFirst().encoding();
    }
}
