package io.github.amansingh01.toolgate.agents;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AgentRepository extends JpaRepository<AgentAccount, Long> {

    Optional<AgentAccount> findByName(String name);

    Optional<AgentAccount> findByTokenHash(String tokenHash);

    Optional<AgentAccount> findByOauthClientId(String oauthClientId);

    List<AgentAccount> findAllByOrderByNameAsc();

    List<AgentAccount> findByOwnerOrderByNameAsc(String owner);

    /** The bootstrap agent, created once even when several instances start at the same moment. */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO agent (name, display_name, owner, token_hash, token_hint, allowed_servers, allowed_tools,
                               enabled, created_at, created_by, token_issued_at, version)
            VALUES (:name, 'Bootstrap agent', :owner, :tokenHash, :tokenHint, '*', '*', TRUE, :now,
                    'toolgate:bootstrap', :now, 0)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertBootstrapAgent(@Param("name") String name, @Param("owner") String owner,
                             @Param("tokenHash") String tokenHash, @Param("tokenHint") String tokenHint,
                             @Param("now") Instant now);

    /** Records use at most about once a minute per agent, so calls don't turn into writes. */
    @Modifying
    @Transactional
    @Query("UPDATE AgentAccount a SET a.lastUsedAt = :now WHERE a.id = :id AND (a.lastUsedAt IS NULL OR a.lastUsedAt < :before)")
    int touch(@Param("id") long id, @Param("now") Instant now, @Param("before") Instant before);
}
