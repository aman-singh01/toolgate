package io.github.amansingh01.toolgate.secrets;

/**
 * Wraps and unwraps the data keys that encrypt stored secrets. toolgate never stores a data key in
 * the clear: only wrapped, together with a reference to the key that wrapped it.
 */
public interface KeyProvider {

    /** What the provider is called in the admin API and the logs: {@code local} or {@code vault}. */
    String name();

    /** The reference of the key new data keys are wrapped with, stored with each secret. */
    String currentKeyRef();

    /** Wraps a data key. {@code context} names the secret, so a wrapped key copied to another row fails. */
    String wrap(byte[] dataKey, String context);

    /** Unwraps a data key wrapped under {@code keyRef}; throws IllegalStateException if it can't. */
    byte[] unwrap(String wrapped, String keyRef, String context);

    /** Whether this wrapped key already uses the newest key, so rotation can leave it alone. */
    boolean isCurrent(String wrapped, String keyRef);

    /** The same data key, wrapped under the newest key. */
    String rewrap(String wrapped, String keyRef, String context);

    /** Forgets anything cached about which key is newest, before a rotation or a status report. */
    default void refresh() {
    }

    /** A short description of the key each wrapped key uses, for counting rows per key. */
    default String describe(String wrapped, String keyRef) {
        return keyRef;
    }
}
