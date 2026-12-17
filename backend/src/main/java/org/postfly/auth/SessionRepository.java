package org.postfly.auth;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SessionRepository extends JpaRepository<Session, UUID> {

    /**
     * The session with its user, read in one statement.
     *
     * @param tokenHash the token as {@link SessionToken#hash} returns it
     */
    @Query("SELECT s FROM Session s JOIN FETCH s.user WHERE s.tokenHash = :tokenHash")
    Optional<Session> findByTokenHash(@Param("tokenHash") String tokenHash);

    /**
     * Notes that the session was used. If it has been deleted in the meantime, for example by a
     * sign-out in another tab, nothing happens: that is why this is a statement and not a change of
     * the entity, which would fail then.
     */
    @Transactional
    @Modifying
    @Query(value = "UPDATE sessions SET last_seen_at = :now WHERE id = :id", nativeQuery = true)
    void noteUse(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * @return how many sessions were deleted: one, or none if no session has this token
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM Session s WHERE s.tokenHash = :tokenHash")
    int deleteByTokenHash(@Param("tokenHash") String tokenHash);

    /** Signs the user out everywhere. */
    @Transactional
    @Modifying
    @Query("DELETE FROM Session s WHERE s.user = :user")
    int deleteByUser(@Param("user") User user);

    /**
     * Deletes the sessions that sign nobody in any more.
     *
     * @param now sessions that ended before this time are deleted
     * @param unusedSince and so are sessions that were last used before this time
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM Session s WHERE s.expiresAt <= :now OR s.lastSeenAt <= :unusedSince")
    int deleteEnded(@Param("now") Instant now, @Param("unusedSince") Instant unusedSince);
}
