package io.github.amansingh01.toolgate.accounts;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    Optional<Account> findByUsername(String username);

    Optional<Account> findByTokenHash(String tokenHash);

    List<Account> findAllByOrderByUsernameAsc();

    long countByRoleAndEnabledTrue(Role role);

    /** Locks the enabled admins, so two requests can't each remove one of the last two. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    List<Account> findByRoleAndEnabledTrue(Role role);

    /** The bootstrap admin, created once even when several instances start at the same moment. */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO account (username, display_name, role, token_hash, token_hint, enabled, created_at,
                                 created_by, token_issued_at, token_expires_at, version)
            VALUES (:username, 'Bootstrap admin', 'ADMIN', :tokenHash, :tokenHint, TRUE, :now, 'toolgate:bootstrap',
                    :now, :expiresAt, 0)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertBootstrapAdmin(@Param("username") String username, @Param("tokenHash") String tokenHash,
                             @Param("tokenHint") String tokenHint, @Param("now") Instant now,
                             @Param("expiresAt") Instant expiresAt);

    /** Records use at most about once a minute per account, so reads don't turn into writes. */
    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.lastUsedAt = :now WHERE a.id = :id AND (a.lastUsedAt IS NULL OR a.lastUsedAt < :before)")
    int touch(@Param("id") long id, @Param("now") Instant now, @Param("before") Instant before);

    @Modifying
    @Transactional
    @Query("UPDATE Account a SET a.lastSsoAt = :now WHERE a.id = :id AND (a.lastSsoAt IS NULL OR a.lastSsoAt < :before)")
    int touchSso(@Param("id") long id, @Param("now") Instant now, @Param("before") Instant before);
}
