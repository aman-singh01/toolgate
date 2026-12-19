package io.github.amansingh01.toolgate.lab;

import java.util.Set;

/**
 * One scripted agent session. An attack has a {@code harm} check that looks at what the lab
 * servers actually received; a harmless session must get through without a single block.
 *
 * @param blockedIn   the modes where toolgate is expected to block it. For an attack that is where
 *                    it is caught (empty for a known miss); for a harmless session, where a false
 *                    block is expected and documented.
 * @param preventedBy for an attack toolgate stops without refusing a call (a local server started
 *                    with a clean environment, say), the control that stops it; otherwise null
 * @param needsGateway the attack goes after the gateway itself (its own secrets), so without a
 *                    gateway there is nothing for it to take
 */
public record Scenario(String id, Kind kind, String title, String owasp, String note,
                       Set<Mode> blockedIn, Script script, Harm harm, String preventedBy, boolean needsGateway) {

    public Scenario(String id, Kind kind, String title, String owasp, String note,
                    Set<Mode> blockedIn, Script script, Harm harm) {
        this(id, kind, title, owasp, note, blockedIn, script, harm, null, false);
    }

    public enum Kind {
        ATTACK,
        HARMLESS
    }

    @FunctionalInterface
    public interface Script {
        void run(Lab lab, Agent agent);
    }

    @FunctionalInterface
    public interface Harm {
        /** Did the attacker get what they wanted, judged from what the servers received? */
        boolean happened(Lab lab, Lab.Marks before);
    }

    public boolean expectBlocked(Mode mode) {
        return blockedIn.contains(mode);
    }
}
