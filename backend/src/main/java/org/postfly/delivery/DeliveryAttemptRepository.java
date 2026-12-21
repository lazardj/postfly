package org.postfly.delivery;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface DeliveryAttemptRepository extends JpaRepository<DeliveryAttempt, UUID> {

    /** The attempts of one delivery, first attempt first. */
    @Query(
            """
            select a from DeliveryAttempt a
            where a.delivery.id = :deliveryId
            order by a.attemptNumber, a.id
            """)
    List<DeliveryAttempt> findByDeliveryId(UUID deliveryId);

    /**
     * The attempts of several deliveries in one read: those of one delivery together, first attempt
     * first.
     *
     * @param deliveryIds at least one id
     */
    @Query(
            """
            select a from DeliveryAttempt a
            where a.delivery.id in :deliveryIds
            order by a.delivery.id, a.attemptNumber, a.id
            """)
    List<DeliveryAttempt> findByDeliveryIds(Collection<UUID> deliveryIds);

    /**
     * How many attempts were made in each part of a period, by what they came to. A part without an
     * attempt has no row.
     *
     * <p>This is SQL, because JPA cannot put a moment into one of several parts of a period. It
     * reads the attempts of the period by their time, through the index {@code attempts_time},
     * which has their status too, so it costs by what was tried in the period.
     *
     * @param bounds where the parts of the period begin, the earliest first, and where the last one
     *     ends. The first part is number 1.
     * @param since the first of the bounds
     * @param until the last of them
     */
    @Query(
            value =
                    """
                    SELECT width_bucket(a.attempted_at, CAST(:bounds AS timestamptz[])) AS "part",
                           count(*) FILTER (WHERE a.status_code BETWEEN 200 AND 299)
                             AS "succeeded",
                           count(*) FILTER (WHERE a.status_code NOT BETWEEN 200 AND 299)
                             AS "otherStatus",
                           count(*) FILTER (WHERE a.status_code IS NULL) AS "noAnswer"
                    FROM delivery_attempts a
                    WHERE a.attempted_at >= :since AND a.attempted_at < :until
                    GROUP BY 1
                    """,
            nativeQuery = true)
    List<AttemptCount> countByResultInParts(Instant[] bounds, Instant since, Instant until);
}
