package io.github.amansingh01.toolgate.provenance;

/**
 * The three parts of the Rule of Two. A tool is labelled with what calling it means for the
 * session: its result is untrusted, its result is private, or the call itself sends data out or
 * changes something outside.
 */
public enum DataLabel {
    /** The result may contain text an attacker wrote: a web page, an issue, an email, a shared note. */
    UNTRUSTED("read untrusted content", "untrusted content"),
    /** The result holds data the user would not want published: a private repo, a database row, a file. */
    PRIVATE("read private data", "private data"),
    /** The call sends data out or changes state: an email, a pull request, a payment, a web request. */
    EXTERNAL("send data out", "a way to send data out");

    private final String verb;
    private final String noun;

    DataLabel(String verb, String noun) {
        this.verb = verb;
        this.noun = noun;
    }

    /** "read untrusted content", for "this tool would ..." */
    public String verb() {
        return verb;
    }

    /** "untrusted content", for lists of what a session holds. */
    public String noun() {
        return noun;
    }
}
