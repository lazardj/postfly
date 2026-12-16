package org.postfly.sources;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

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

    /**
     * The source, to change it in the calling transaction. Until that transaction ends, nobody else
     * changes or deletes the source: they wait. So of two changes at the same moment the second one
     * sees what the first one did, and what the two leave behind fits together.
     *
     * <p>Webhooks are not held up. Storing an event needs the source to stay, and this lock lets it
     * stay.
     */
    @Query(value = "SELECT * FROM sources WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<Source> lockById(UUID id);

    /**
     * Deletes the source with its connections, events and deliveries. This is one statement, so
     * that it says for sure whether there was something to delete.
     *
     * @return how many sources were deleted: 1, or 0 if there is none with this id
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Source s where s.id = :id")
    int deleteWithId(UUID id);
}
