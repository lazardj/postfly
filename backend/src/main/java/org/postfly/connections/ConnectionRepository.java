package org.postfly.connections;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * A connection to a source or a destination that does not exist is refused by the database when it
 * is written: {@code saveAndFlush} throws a {@link
 * org.springframework.dao.DataIntegrityViolationException} then.
 */
public interface ConnectionRepository extends JpaRepository<Connection, UUID> {

    /** All connections, oldest first. */
    List<Connection> findAllByOrderById();

    /** The connections of one source, enabled or not, oldest first. */
    List<Connection> findBySourceIdOrderById(UUID sourceId);

    /**
     * The enabled connections of a source, oldest first, for creating deliveries through them.
     *
     * <p>Until the calling transaction ends, none of them can be deleted: a deletion waits. So a
     * delivery created for one of them in that transaction cannot fail because the connection has
     * just gone. Changes to a connection's settings are not held up.
     */
    @Query(
            value =
                    """
                    SELECT * FROM connections
                    WHERE source_id = :sourceId AND enabled
                    ORDER BY id
                    FOR KEY SHARE
                    """,
            nativeQuery = true)
    List<Connection> lockEnabledBySourceId(UUID sourceId);

    /**
     * Deletes the connection with its deliveries. The events stay. This is one statement, so that
     * it says for sure whether there was something to delete.
     *
     * @return how many connections were deleted: 1, or 0 if there is none with this id
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Connection c where c.id = :id")
    int deleteWithId(UUID id);
}
