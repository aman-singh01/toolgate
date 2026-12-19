package io.github.amansingh01.toolgate.pinning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import io.github.amansingh01.toolgate.config.ToolgateProperties.PinMode;
import io.github.amansingh01.toolgate.pinning.ToolCheck.Outcome;
import java.time.Clock;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Rug-pull defence. Every tool is pinned to a hash of its definition the first time it is
 * approved; if the upstream later serves a different description or schema, the tool is hidden
 * from the agent and every call to it is blocked until a human reviews the change.
 */
@Service
public class PinningService {

    private static final Logger log = LoggerFactory.getLogger(PinningService.class);
    private static final int MAX_ATTEMPTS = 5;
    static final String AUTO_APPROVER = "toolgate:trust-on-first-use";

    private final ToolPinRepository pins;
    private final ToolFingerprint fingerprint;
    private final TransactionTemplate tx;
    private final ToolgateProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PoisoningScanner scanner;

    public PinningService(ToolPinRepository pins, ToolFingerprint fingerprint, TransactionTemplate tx,
                          ToolgateProperties properties, Clock clock, ObjectMapper mapper, PoisoningScanner scanner) {
        this.mapper = mapper;
        this.scanner = scanner;
        this.pins = pins;
        this.fingerprint = fingerprint;
        this.tx = tx;
        this.properties = properties;
        this.clock = clock;
    }

    /** Checks one tool from an upstream tools/list reply and records what was seen. */
    public ToolCheck observe(String upstream, JsonNode tool) {
        String name = tool.path("name").asText();
        String hash = fingerprint.hash(tool);
        String definition = fingerprint.canonicalJson(tool);
        String poisoned = properties.pinning().scanNewTools() ? PoisoningScanner.summary(scanner.scan(tool)) : null;

        // Optimistic locking: concurrent sessions may observe the same tool at once.
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> observeOnce(upstream, name, hash, definition, poisoned));
            } catch (ObjectOptimisticLockingFailureException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                log.debug("Retrying pin update for {}/{} after a concurrent change", upstream, name);
            }
        }
    }

    /**
     * {@code poisoned} is what {@link PoisoningScanner} found in this definition, or null. A new
     * tool that looks poisoned is never pinned on trust: it waits for an admin, in either mode.
     */
    private ToolCheck observeOnce(String upstream, String name, String hash, String definition, String poisoned) {
        Instant now = clock.instant();
        Optional<ToolPin> existing = pins.findByUpstreamAndToolName(upstream, name);
        if (existing.isEmpty()) {
            boolean trustOnFirstUse = properties.pinning().mode() == PinMode.TRUST_ON_FIRST_USE && poisoned == null;
            int inserted = trustOnFirstUse
                    ? pins.insertIfAbsent(upstream, name, PinStatus.APPROVED.name(), hash, definition,
                            null, null, now, now, AUTO_APPROVER)
                    : pins.insertIfAbsent(upstream, name, PinStatus.PENDING_APPROVAL.name(), null, null,
                            hash, definition, now, null, null);
            ToolPin pin = pins.findByUpstreamAndToolName(upstream, name).orElseThrow();
            if (inserted == 1) {
                if (poisoned != null) {
                    return new ToolCheck(upstream, name, Outcome.QUARANTINED, pin.getId(),
                            "first seen; " + QUARANTINE_REASON + poisoned);
                }
                return trustOnFirstUse
                        ? new ToolCheck(upstream, name, Outcome.NEWLY_PINNED, pin.getId(),
                                "first seen; pinned on trust")
                        : new ToolCheck(upstream, name, Outcome.PENDING_APPROVAL, pin.getId(),
                                "first seen; waiting for an admin to approve it");
            }
            existing = Optional.of(pin); // another session pinned it first
        }

        ToolPin pin = existing.get();
        return switch (pin.getStatus()) {
            case APPROVED -> {
                if (hash.equals(pin.getPinnedHash())) {
                    pins.touch(pin.getId(), now);
                    yield new ToolCheck(upstream, name, Outcome.ALLOWED, pin.getId(), "matches pin");
                }
                pin.markChanged(hash, definition, now);
                pins.saveAndFlush(pin);
                yield new ToolCheck(upstream, name, Outcome.CHANGED, pin.getId(),
                        "definition changed after approval (" + changedFieldsSummary(pin) + ")");
            }
            case CHANGED -> {
                boolean newVersion = !hash.equals(pin.getPinnedHash()) && pin.updatePending(hash, definition, now);
                if (!newVersion) {
                    pins.touch(pin.getId(), now);
                }
                yield new ToolCheck(upstream, name, Outcome.CHANGED, pin.getId(),
                        "definition changed after approval; waiting for review");
            }
            case PENDING_APPROVAL -> {
                if (!pin.updatePending(hash, definition, now)) {
                    pins.touch(pin.getId(), now);
                }
                yield poisoned != null
                        ? new ToolCheck(upstream, name, Outcome.QUARANTINED, pin.getId(), QUARANTINE_REASON + poisoned)
                        : new ToolCheck(upstream, name, Outcome.PENDING_APPROVAL, pin.getId(),
                                "waiting for an admin to approve it");
            }
            case REJECTED -> {
                pins.touch(pin.getId(), now);
                yield new ToolCheck(upstream, name, Outcome.REJECTED, pin.getId(), "rejected by an admin");
            }
        };
    }

    /**
     * The verdict on a tools/call. {@code detected} is set when this check is what caught a
     * change: the server's current definition no longer matched the approved pin, and the pin has
     * just been marked {@code CHANGED}.
     */
    public record CallVerdict(ToolCheck check, ToolCheck detected) {
    }

    /** Decides whether a tools/call may go through, from the stored pin alone. Read-only. */
    public ToolCheck checkCall(String upstream, String toolName) {
        return checkCall(upstream, toolName, null, null).check();
    }

    /**
     * Decides whether a tools/call may go through. When {@code current} (the server's definition
     * of the tool right now, with {@code currentHash}, its pinning hash) is given and differs from
     * an approved pin, the pin is marked
     * {@code CHANGED} on the spot, exactly as if the agent had listed tools, and the call is
     * blocked.
     */
    public CallVerdict checkCall(String upstream, String toolName, JsonNode current, String currentHash) {
        Optional<ToolPin> found = pins.findByUpstreamAndToolName(upstream, toolName);
        if (found.isEmpty()) {
            return new CallVerdict(new ToolCheck(upstream, toolName, Outcome.UNKNOWN, null,
                    "toolgate has not seen this tool in a tools/list reply, so it has no pin"), null);
        }
        ToolPin pin = found.get();
        if (current != null && pin.getStatus() == PinStatus.APPROVED && !currentHash.equals(pin.getPinnedHash())) {
            ToolCheck observed = observe(upstream, current);
            if (observed.usable()) {
                // Someone approved this exact version between the read above and now.
                return new CallVerdict(observed, null);
            }
            boolean caughtHere = observed.outcome() == Outcome.CHANGED
                    && observed.reason().startsWith("definition changed after approval (");
            return new CallVerdict(new ToolCheck(upstream, toolName, observed.outcome(), observed.pinId(),
                    CHANGED_BEFORE_CALL), caughtHere ? observed : null);
        }
        ToolCheck check = switch (pin.getStatus()) {
            case APPROVED -> new ToolCheck(upstream, toolName, Outcome.ALLOWED, pin.getId(), "matches pin");
            case CHANGED -> new ToolCheck(upstream, toolName, Outcome.CHANGED, pin.getId(),
                    "this tool's definition changed after it was approved; an admin has to review it");
            case PENDING_APPROVAL -> {
                String poisoned = pendingLooksPoisoned(pin);
                yield poisoned != null
                        ? new ToolCheck(upstream, toolName, Outcome.QUARANTINED, pin.getId(), QUARANTINE_REASON + poisoned)
                        : new ToolCheck(upstream, toolName, Outcome.PENDING_APPROVAL, pin.getId(),
                                "this tool has not been approved yet");
            }
            case REJECTED -> new ToolCheck(upstream, toolName, Outcome.REJECTED, pin.getId(),
                    "an admin rejected this tool");
        };
        return new CallVerdict(check, null);
    }

    static final String QUARANTINE_REASON = "held for review because its definition looks poisoned: ";

    /** What the scanner finds in the version waiting for review, or null. */
    private String pendingLooksPoisoned(ToolPin pin) {
        if (!properties.pinning().scanNewTools() || pin.getPendingDefinition() == null) {
            return null;
        }
        try {
            return PoisoningScanner.summary(scanner.scan(mapper.readTree(pin.getPendingDefinition())));
        } catch (Exception e) {
            return null;
        }
    }

    static final String CHANGED_BEFORE_CALL = "this tool's definition changed after it was approved "
            + "(toolgate checked the server's current definition just before the call); an admin has to review it";

    /**
     * Approves the version waiting for review. The caller must say which hash they reviewed, so a
     * server that swaps its definition again between review and approval can't slip through.
     */
    public ToolPin approve(long pinId, String reviewedHash, String admin) {
        return tx.execute(status -> {
            ToolPin pin = pins.findById(pinId).orElseThrow(() -> new NoSuchElementException("No pin " + pinId));
            if (pin.getPendingHash() == null) {
                throw new PinConflictException("Pin " + pinId + " has nothing waiting for approval");
            }
            if (!pin.getPendingHash().equals(reviewedHash)) {
                throw new PinConflictException("The definition changed since you reviewed it. "
                        + "Expected hash " + pin.getPendingHash() + ", got " + reviewedHash);
            }
            pin.approvePending(admin, clock.instant());
            return pins.saveAndFlush(pin);
        });
    }

    public ToolPin reject(long pinId, String admin) {
        return tx.execute(status -> {
            ToolPin pin = pins.findById(pinId).orElseThrow(() -> new NoSuchElementException("No pin " + pinId));
            if (pin.getStatus() == PinStatus.APPROVED) {
                throw new PinConflictException("Pin " + pinId + " is approved and unchanged; nothing to reject");
            }
            pin.reject(admin, clock.instant());
            return pins.saveAndFlush(pin);
        });
    }

    private String changedFieldsSummary(ToolPin pin) {
        try {
            JsonNode before = mapper.readTree(pin.getPinnedDefinition());
            JsonNode after = mapper.readTree(pin.getPendingDefinition());
            return String.join(", ", fingerprint.changedFields(before, after)) + " changed";
        } catch (Exception e) {
            return "definition changed";
        }
    }
}
