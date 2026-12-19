package io.github.amansingh01.toolgate.pinning;

/** The verdict on one tool, either while listing tools or before a call. */
public record ToolCheck(String upstream, String toolName, Outcome outcome, Long pinId, String reason) {

    public enum Outcome {
        /** Pinned, approved and unchanged. */
        ALLOWED,
        /** Seen for the first time and pinned on trust (trust-on-first-use mode). */
        NEWLY_PINNED,
        /** Waiting for an admin to approve its first version. */
        PENDING_APPROVAL,
        /**
         * Seen for the first time looking poisoned (see {@link PoisoningScanner}), so not trusted on
         * first use: held for an admin to review, like {@link #PENDING_APPROVAL}.
         */
        QUARANTINED,
        /** Its definition no longer matches the approved pin. */
        CHANGED,
        /** An admin rejected it. */
        REJECTED,
        /** toolgate has never seen this tool in a tools/list reply. */
        UNKNOWN,
        /** The tool has a pin, but the server's current tool list no longer has it. */
        REMOVED
    }

    public boolean usable() {
        return outcome == Outcome.ALLOWED || outcome == Outcome.NEWLY_PINNED;
    }
}
