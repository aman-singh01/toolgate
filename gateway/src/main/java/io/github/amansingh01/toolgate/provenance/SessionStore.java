package io.github.amansingh01.toolgate.provenance;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Where each agent session's provenance lives: which labels it has picked up, from which calls,
 * and fingerprints of the untrusted or private results it has seen.
 *
 * <p>The one guarantee every store gives: {@link #locked} runs its work while no other call in
 * the same session, on any toolgate instance sharing the store, can read or change that session.
 * That is what stops two calls fired in parallel (or sent to two different instances) from both
 * passing the Rule of Two on the assumption that the other hasn't happened yet.
 */
public interface SessionStore {

    /**
     * Runs {@code work} with the session locked, creating the session if it is new. Changes made
     * through the {@link LockedSession} are kept only if {@code work} returns normally.
     *
     * @param withSources whether {@code work} needs the fingerprinted results (only outbound calls do)
     * @throws SessionStoreUnavailableException if the session can't be locked or saved in time
     */
    <T> T locked(String sessionId, boolean withSources, Function<LockedSession, T> work);

    /** Adds fingerprinted results to a session, keeping at most {@link SessionState#MAX_SOURCES}. */
    void addSources(String sessionId, List<DataSource> sources);

    Optional<SessionState.View> view(String sessionId);

    /** Live sessions, most recently active first. */
    List<SessionState.View> views();

    /** One session, as seen while it is locked. */
    interface LockedSession {

        /** Counts this call and returns its number within the session (1, 2, ...). */
        int nextCall();

        /** What the session holds, label by label, as of the start of this call. */
        Map<DataLabel, List<Evidence>> evidence();

        /** Fingerprinted results, oldest first. Empty unless asked for with {@code withSources}. */
        List<DataSource> sources();

        /** Gives the session a label. */
        void grant(Evidence evidence);
    }
}
