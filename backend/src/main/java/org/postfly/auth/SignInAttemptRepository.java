package org.postfly.auth;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every statement here runs in a transaction of its own and gives its connection back when it is
 * done. That is why the reads are transactional too: {@link SignInAttempts} runs several of these
 * statements in one call, and a read without a transaction would keep its connection until the end
 * of that call, while the next statement asks for another one. Requests that each keep one
 * connection and wait for a second can use up the pool and then wait for each other.
 */
@Transactional(readOnly = true)
public interface SignInAttemptRepository extends JpaRepository<SignInAttempt, UUID> {

    /** How many attempts from this address there are that were made after the given time. */
    long countByAddressAndAttemptedAtAfter(String address, Instant since);

    /**
     * How many attempts for this email address count that were made after the given time. One
     * address counts for no more of them than the given number, which is the number of attempts
     * that it may make itself. What it has written down beyond that is about to be refused and
     * taken back. If that counted, an address that sends many sign-ins at the same moment would
     * close the email address to everyone else for as long as it goes on.
     *
     * <p>SQL, because it sums over groups.
     */
    @Query(
            value =
                    """
                    SELECT CAST(coalesce(sum(least(attempts, :mostOfOneAddress)), 0) AS bigint)
                    FROM (
                        SELECT count(*) AS attempts
                        FROM sign_in_attempts
                        WHERE email_hash = :emailHash AND attempted_at > :since
                        GROUP BY address
                    ) of_one_address
                    """,
            nativeQuery = true)
    long countForEmail(
            @Param("emailHash") String emailHash,
            @Param("since") Instant since,
            @Param("mostOfOneAddress") int mostOfOneAddress);

    /** When the earliest of those attempts from this address was made. */
    @Query(
            "SELECT min(a.attemptedAt) FROM SignInAttempt a"
                    + " WHERE a.address = :address AND a.attemptedAt > :since")
    Optional<Instant> earliestFromAddress(
            @Param("address") String address, @Param("since") Instant since);

    /** When the earliest of those attempts for this email address was made. */
    @Query(
            "SELECT min(a.attemptedAt) FROM SignInAttempt a"
                    + " WHERE a.emailHash = :emailHash AND a.attemptedAt > :since")
    Optional<Instant> earliestForEmail(
            @Param("emailHash") String emailHash, @Param("since") Instant since);

    /** Takes one attempt back. Nothing happens if it is gone already. */
    @Transactional
    @Modifying
    @Query("DELETE FROM SignInAttempt a WHERE a.id = :id")
    int forget(@Param("id") UUID id);

    /** Deletes the attempts that are no longer counted: those made at this time or before. */
    @Transactional
    @Modifying
    @Query("DELETE FROM SignInAttempt a WHERE a.attemptedAt <= :until")
    int deleteMadeUntil(@Param("until") Instant until);
}
