package io.github.amansingh01.toolgate.pinning;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ToolPinRepository extends JpaRepository<ToolPin, Long> {

    Optional<ToolPin> findByUpstreamAndToolName(String upstream, String toolName);

    List<ToolPin> findByUpstreamOrderByToolName(String upstream);

    List<ToolPin> findAllByOrderByUpstreamAscToolNameAsc();

    List<ToolPin> findByStatusOrderByLastSeenAtDesc(PinStatus status);

    /**
     * Records that a tool was seen again. A bulk update on purpose: it does not bump the
     * optimistic-lock version, so many sessions listing the same tool never conflict.
     */
    @Modifying
    @Query("UPDATE ToolPin p SET p.lastSeenAt = :now WHERE p.id = :id AND p.lastSeenAt < :now")
    int touch(@Param("id") long id, @Param("now") Instant now);

    /**
     * Creates the pin for a tool seen for the first time. Many agent sessions can list the same
     * new tool at the same moment, so this relies on the unique (upstream, tool_name) constraint:
     * exactly one insert wins and the rest are no-ops. Returns 1 for the winner, 0 otherwise.
     */
    @Modifying
    @Query(value = """
            INSERT INTO tool_pin (upstream, tool_name, status, pinned_hash, pinned_definition,
                                  pending_hash, pending_definition, first_seen_at, last_seen_at,
                                  decided_at, decided_by, change_count, version)
            VALUES (:upstream, :toolName, :status, :pinnedHash, :pinnedDefinition,
                    :pendingHash, :pendingDefinition, :now, :now,
                    :decidedAt, :decidedBy, 0, 0)
            ON CONFLICT (upstream, tool_name) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("upstream") String upstream,
                       @Param("toolName") String toolName,
                       @Param("status") String status,
                       @Param("pinnedHash") String pinnedHash,
                       @Param("pinnedDefinition") String pinnedDefinition,
                       @Param("pendingHash") String pendingHash,
                       @Param("pendingDefinition") String pendingDefinition,
                       @Param("now") Instant now,
                       @Param("decidedAt") Instant decidedAt,
                       @Param("decidedBy") String decidedBy);
}
