package org.postfly.destinations;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * A destination that a connection still uses cannot be deleted. The database refuses it when the
 * deletion is written: {@code flush} throws a {@link
 * org.springframework.dao.DataIntegrityViolationException} then.
 */
public interface DestinationRepository extends JpaRepository<Destination, UUID> {

    /** All destinations, oldest first. */
    List<Destination> findAllByOrderById();
}
