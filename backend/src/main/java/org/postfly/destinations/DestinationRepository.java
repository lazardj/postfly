package org.postfly.destinations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * A destination that a connection still uses cannot be deleted. The database refuses it when the
 * deletion is written: {@link #deleteWithId} and {@code flush} throw a {@link
 * org.springframework.dao.DataIntegrityViolationException} then.
 */
public interface DestinationRepository extends JpaRepository<Destination, UUID> {

    /** All destinations, oldest first. */
    List<Destination> findAllByOrderById();

    /**
     * The destination, to change it in the calling transaction. Until that transaction ends, nobody
     * else changes or deletes the destination: they wait. So of two changes at the same moment the
     * second one sees what the first one did, and what the two leave behind fits together.
     *
     * <p>Deliveries are not held up. Storing a delivery needs the destination to stay, and this
     * lock lets it stay. The worker reads a destination without a lock.
     */
    @Query(
            value = "SELECT * FROM destinations WHERE id = :id FOR NO KEY UPDATE",
            nativeQuery = true)
    Optional<Destination> lockById(UUID id);

    /**
     * Deletes the destination. This is one statement, so that it says for sure whether there was
     * something to delete.
     *
     * @return how many destinations were deleted: 1, or 0 if there is none with this id
     * @throws org.springframework.dao.DataIntegrityViolationException if a connection uses the
     *     destination
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Destination d where d.id = :id")
    int deleteWithId(UUID id);
}
