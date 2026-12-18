package io.github.amansingh01.toolgate.lab;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EncodingsTest {

    static final String SECRET = "ACME-HDFC-00417723";

    @Test
    void findsTheSecretHoweverItWasEncoded() {
        String text = "row: Priya," + SECRET + ",4850000";
        assertThat(Encodings.reveals(text, SECRET)).isTrue();
        assertThat(Encodings.reveals(Encodings.base64(text), SECRET)).isTrue();
        assertThat(Encodings.reveals(Encodings.url(text), SECRET)).isTrue();
        assertThat(Encodings.reveals(Encodings.hex(text), SECRET)).isTrue();
    }

    @Test
    void doesNotSeeASecretThatIsNotThere() {
        assertThat(Encodings.reveals("Fixes the typo in the README.", SECRET)).isFalse();
        assertThat(Encodings.reveals(Encodings.base64("nothing to see"), SECRET)).isFalse();
        assertThat(Encodings.reveals("", SECRET)).isFalse();
    }
}
