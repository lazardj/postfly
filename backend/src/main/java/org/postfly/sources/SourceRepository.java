package org.postfly.sources;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * A slug that is already taken shows when the change is written to the database: {@code
 * saveAndFlush} throws a {@link org.springframework.dao.DataIntegrityViolationException} then.
 *
 * <p>Deleting a source also deletes its connections, events and deliveries. The database does that.
 */
public interface SourceRepository extends JpaRepository<Source, UUID> {

    Optional<Source> findBySlug(String slug);

    /** All sources, oldest first. */
    List<Source> findAllByOrderById();
}
