package io.github.amansingh01.toolgate.pinning;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ServerPinRepository extends JpaRepository<ServerPin, Long> {

    Optional<ServerPin> findByUpstream(String upstream);

    List<ServerPin> findAllByOrderByUpstreamAsc();

    /** Pins the first version seen. Exactly one of several sessions opening at once wins; returns 1 for it. */
    @Modifying
    @Query(value = """
            INSERT INTO server_pin (upstream, server_name, approved_version, reported_version,
                                    first_seen_at, last_seen_at, decided_at, decided_by)
            VALUES (:upstream, :serverName, :version, :version, :now, :now, :now, :decidedBy)
            ON CONFLICT (upstream) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("upstream") String upstream, @Param("serverName") String serverName,
                       @Param("version") String version, @Param("now") Instant now,
                       @Param("decidedBy") String decidedBy);

    /** Records the version the server reports now. Returns 1 if it differs from the last one recorded. */
    @Modifying
    @Query(value = """
            UPDATE server_pin SET reported_version = :version, server_name = :serverName, last_seen_at = :now
            WHERE upstream = :upstream AND reported_version <> :version
            """, nativeQuery = true)
    int report(@Param("upstream") String upstream, @Param("serverName") String serverName,
               @Param("version") String version, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE ServerPin p SET p.lastSeenAt = :now WHERE p.upstream = :upstream AND p.lastSeenAt < :now")
    int touch(@Param("upstream") String upstream, @Param("now") Instant now);

    /** Approves the version the server reports, if it is still the one the admin reviewed. */
    @Modifying
    @Query(value = """
            UPDATE server_pin SET approved_version = :version, decided_at = :now, decided_by = :admin
            WHERE upstream = :upstream AND reported_version = :version
            """, nativeQuery = true)
    int approve(@Param("upstream") String upstream, @Param("version") String version,
                @Param("now") Instant now, @Param("admin") String admin);
}
