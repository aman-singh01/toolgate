package io.github.amansingh01.toolgate.provenance;

import java.time.Instant;
import java.util.Set;

/**
 * Fingerprints of one labelled tool result. Only hashes are kept, never the text, so the ledger
 * does not become a second copy of the private data it protects.
 */
public record DataSource(DataLabel label, String upstream, String tool, int call, Instant at, Set<Long> fingerprints) {

    public DataSource {
        fingerprints = Set.copyOf(fingerprints);
    }

    /** "get_file_contents (github)" */
    public String origin() {
        return tool + " (" + upstream + ")";
    }
}
