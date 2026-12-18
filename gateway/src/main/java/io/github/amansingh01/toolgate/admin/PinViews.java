package io.github.amansingh01.toolgate.admin;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.amansingh01.toolgate.pinning.PinStatus;
import io.github.amansingh01.toolgate.pinning.ToolPin;
import java.time.Instant;
import java.util.List;

final class PinViews {

    private PinViews() {
    }

    record PinSummary(long id, String upstream, String toolName, PinStatus status, String pinnedHash,
                      String pendingHash, int changeCount, Instant firstSeenAt, Instant lastSeenAt,
                      Instant decidedAt, String decidedBy) {

        static PinSummary of(ToolPin pin) {
            return new PinSummary(pin.getId(), pin.getUpstream(), pin.getToolName(), pin.getStatus(),
                    pin.getPinnedHash(), pin.getPendingHash(), pin.getChangeCount(), pin.getFirstSeenAt(),
                    pin.getLastSeenAt(), pin.getDecidedAt(), pin.getDecidedBy());
        }
    }

    /** Everything a reviewer needs: both versions, which fields changed and a description diff. */
    record PinDetail(PinSummary pin, JsonNode pinnedDefinition, JsonNode pendingDefinition,
                     List<String> changedFields, List<String> descriptionDiff) {
    }

    record ApproveRequest(String hash) {
    }
}
