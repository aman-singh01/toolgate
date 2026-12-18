package io.github.amansingh01.toolgate.provenance;

/**
 * Labelled data found in a call's arguments: which argument, where the data came from, and how it
 * was disguised ("as is", "base64-encoded", ...).
 */
public record Flow(String path, DataSource source, String encoding, int matches) {

    public boolean plain() {
        return FlowScanner.PLAIN.equals(encoding);
    }

    /** "the body argument" for a top-level field, "the argument files[0].content" otherwise. */
    public String argument() {
        return path.matches("[A-Za-z0-9_-]+") ? "the " + path + " argument" : "the argument " + path;
    }
}
