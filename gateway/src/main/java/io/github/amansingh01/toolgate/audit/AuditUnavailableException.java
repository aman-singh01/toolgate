package io.github.amansingh01.toolgate.audit;

/**
 * toolgate could not record a decision in time, so it refuses the call rather than let it
 * through without an audit trail.
 */
public class AuditUnavailableException extends RuntimeException {

    public AuditUnavailableException(String message) {
        super(message);
    }
}
