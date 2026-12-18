package io.github.amansingh01.toolgate.provenance;

/**
 * toolgate could not lock or save an agent session in time (Redis unreachable, or another call
 * held the session too long), so it refuses the call instead of deciding without the history.
 */
public class SessionStoreUnavailableException extends RuntimeException {

    public SessionStoreUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
