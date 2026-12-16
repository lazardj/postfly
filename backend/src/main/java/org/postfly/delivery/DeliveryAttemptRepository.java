package org.postfly.delivery;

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
}
