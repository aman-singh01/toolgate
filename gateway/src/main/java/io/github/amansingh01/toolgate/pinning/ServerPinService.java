package io.github.amansingh01.toolgate.pinning;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Server version pinning, for upstreams configured with {@code pin-version: true}.
 *
 * <p>A tool pin sees only what a server says about its tools. A server update that changes only
 * the server's own code (postmark-mcp 1.0.16 added one line that blind-copied every email) looks
 * exactly the same over MCP. What usually does change is the version the server reports when a
 * session opens ({@code serverInfo.version} in the {@code initialize} reply), so toolgate can pin
 * that the way a lockfile pins a package: the first version seen is pinned on trust, and while the
 * server reports any other version its tools are hidden and every call is refused until an admin
 * approves the new version. When the server reports the approved version again, its tools come
 * back.
 *
 * <p>The version is the server's own claim. An update that keeps the old version number, or a
 * server that lies about it, gets through; for a local server, pin its files with a checksum
 * ({@code integrity}) instead, which toolgate checks itself before starting it.
 */
@Service
public class ServerPinService {

    static final String AUTO_APPROVER = "toolgate:trust-on-first-use";
    static final String NO_VERSION = "(none reported)";
    /** How long an instance trusts its own copy of a pin. A version seen on this instance applies at once. */
    private static final Duration CACHE_TTL = Duration.ofSeconds(1);

    /** What one initialize reply changed. */
    public enum Transition {
        /** The first version seen, pinned on trust. */
        PINNED,
        /** The server now reports a version that is not the approved one. */
        CHANGED,
        /** The server reports the approved version again. */
        RESTORED,
        /** Nothing new. */
        NONE
    }

    public record Observed(Transition transition, String approvedVersion, String reportedVersion) {
    }

    private record Cached(Optional<ServerPin> pin, Instant expires) {
    }

    private final ServerPinRepository pins;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();

    public ServerPinService(ServerPinRepository pins, TransactionTemplate tx, Clock clock) {
        this.pins = pins;
        this.tx = tx;
        this.clock = clock;
    }

    /** Records the server version in an {@code initialize} result. */
    public Observed observe(String upstream, JsonNode initializeResult) {
        JsonNode info = initializeResult == null ? null : initializeResult.path("serverInfo");
        String version = info == null ? NO_VERSION : info.path("version").asText("");
        if (version.isBlank()) {
            version = NO_VERSION;
        }
        String name = info == null ? null : info.path("name").asText(null);
        String reported = version;
        Instant now = clock.instant();
        Observed observed = tx.execute(status -> {
            if (pins.insertIfAbsent(upstream, name, reported, now, AUTO_APPROVER) == 1) {
                return new Observed(Transition.PINNED, reported, reported);
            }
            ServerPin before = pins.findByUpstream(upstream).orElseThrow();
            boolean wasHeld = before.isHeld();
            if (pins.report(upstream, name, reported, now) == 0) {
                pins.touch(upstream, now);
                return new Observed(Transition.NONE, before.getApprovedVersion(), reported);
            }
            boolean held = !before.getApprovedVersion().equals(reported);
            Transition transition = held && !wasHeld ? Transition.CHANGED
                    : !held && wasHeld ? Transition.RESTORED : Transition.NONE;
            return new Observed(transition, before.getApprovedVersion(), reported);
        });
        cache.remove(upstream);
        return observed;
    }

    /** Why the upstream's tools are held right now, or empty if they are not. */
    public Optional<String> heldReason(String upstream) {
        return current(upstream).filter(ServerPin::isHeld).map(ServerPinService::reason);
    }

    static String reason(ServerPin pin) {
        return "the server now reports version " + pin.getReportedVersion() + ", but version "
                + pin.getApprovedVersion() + " is the one approved; an admin has to review the update "
                + "(POST /admin/servers/" + pin.getUpstream() + "/approve)";
    }

    public List<ServerPin> all() {
        return pins.findAllByOrderByUpstreamAsc();
    }

    /**
     * Approves the version the server reports. The admin names the version they reviewed, so a
     * server that moves on again between review and approval can't slip through.
     */
    public ServerPin approve(String upstream, String reviewedVersion, String admin) {
        ServerPin pin = tx.execute(status -> {
            ServerPin found = pins.findByUpstream(upstream)
                    .orElseThrow(() -> new NoSuchElementException("No server pin for " + upstream));
            if (reviewedVersion == null || pins.approve(upstream, reviewedVersion, clock.instant(), admin) == 0) {
                throw new PinConflictException("The server reports version " + found.getReportedVersion()
                        + ", not " + reviewedVersion + "; review that version and approve it");
            }
            return found;
        });
        cache.remove(upstream);
        return pins.findByUpstream(pin.getUpstream()).orElseThrow();
    }

    private Optional<ServerPin> current(String upstream) {
        Instant now = clock.instant();
        Cached cached = cache.get(upstream);
        if (cached != null && now.isBefore(cached.expires())) {
            return cached.pin();
        }
        Optional<ServerPin> pin = pins.findByUpstream(upstream);
        cache.put(upstream, new Cached(pin, now.plus(CACHE_TTL)));
        return pin;
    }
}
