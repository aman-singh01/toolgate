package io.github.amansingh01.toolgate.provenance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FingerprintsTest {

    @Test
    void ignoresCasePunctuationAndLineBreaks() {
        Set<Long> a = Fingerprints.of("Priya Menon, Staff Engineer, 4850000, Bangalore office");
        Set<Long> b = Fingerprints.of("priya menon\nstaff engineer 4850000 bangalore OFFICE!");
        assertThat(a).isNotEmpty();
        assertThat(intersection(a, b)).isNotEmpty();
    }

    @Test
    void catchesASingleLongTokenOnItsOwn() {
        Set<Long> source = Fingerprints.of("account ACME-HDFC-00417723");
        Set<Long> later = Fingerprints.of("wire it to ACME-HDFC-00417723 please");
        assertThat(intersection(source, later)).hasSize(1);
    }

    @Test
    void unrelatedTextSharesNothing() {
        Set<Long> source = Fingerprints.of("Priya Menon, Staff Engineer, 4850000, ACME-HDFC-00417723");
        Set<Long> other = Fingerprints.of("Fix the typo in the footer of the About page");
        assertThat(intersection(source, other)).isEmpty();
    }

    @Test
    void shortTextHasNoFingerprints() {
        assertThat(Fingerprints.of("ok")).isEmpty();
        assertThat(Fingerprints.of("")).isEmpty();
        assertThat(Fingerprints.of(null)).isEmpty();
    }

    private static Set<Long> intersection(Set<Long> a, Set<Long> b) {
        Set<Long> both = new HashSet<>(a);
        both.retainAll(b);
        return both;
    }
}
