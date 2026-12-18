package io.github.amansingh01.toolgate.provenance;

/** How the Rule of Two is enforced. */
public enum PolicyMode {
    /**
     * Meta's rule as written: a session may hold at most two of untrusted input, private data and
     * outbound actions. The call that would add the third waits for a person's approval.
     */
    STRICT,
    /**
     * Narrower: an outbound call waits for approval only when the session has read untrusted
     * content and the call's arguments carry fingerprints of private data. Fewer false blocks, but
     * data the model rewrote or summarised is missed.
     */
    DATA_FLOW,
    /** Decide as STRICT would, but only log what would have been held. For rolling out a policy. */
    MONITOR,
    /** No labels, no fingerprints, no policy. */
    OFF
}
