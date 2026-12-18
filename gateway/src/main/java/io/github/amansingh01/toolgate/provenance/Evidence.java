package io.github.amansingh01.toolgate.provenance;

import java.time.Instant;

/** One call that gave a session one of the three parts: which tool, and when. */
public record Evidence(DataLabel label, String upstream, String tool, int call, Instant at) {

    /** "list_issues on github" */
    public String where() {
        return tool + " on " + upstream;
    }
}
