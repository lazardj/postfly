package org.postfly.events;

import java.util.Optional;
import java.util.UUID;
import org.postfly.common.HeadersConverter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface EventRepository extends JpaRepository<Event, UUID> {

    /**
     * Stores the event, unless the source already has an event with the same dedupe key. Events
     * without a dedupe key are always stored.
     *
     * @return the id of the stored event, or empty if it is a duplicate. {@link #findIdByDedupeKey}
     *     then gives the event that was stored first.
     */
    default Optional<UUID> insertUnlessDuplicate(NewEvent event) {
        return insertUnlessDuplicate(
                event.sourceId(),
                event.dedupeKey(),
                event.method(),
                event.path(),
                event.query(),
                HeadersConverter.toJson(event.headers()),
                event.body(),
                event.contentType(),
                event.verified());
    }

    /**
     * The statement behind {@link #insertUnlessDuplicate(NewEvent)}, which is the one to call.
     *
     * <p>This is SQL, because leaving out a duplicate without an error is something PostgreSQL can
     * do and JPA cannot. Only the id comes back, so the body does not cross the wire twice.
     */
    @Query(
            value =
                    """
                    INSERT INTO events
                      (source_id, dedupe_key, method, path, query, headers, body,
                       content_type, verified)
                    VALUES
                      (:sourceId, :dedupeKey, :method, :path, :query,
                       CAST(:headers AS jsonb), :body, :contentType, :verified)
                    ON CONFLICT (source_id, dedupe_key) WHERE dedupe_key IS NOT NULL
                    DO NOTHING
                    RETURNING id
                    """,
            nativeQuery = true)
    Optional<UUID> insertUnlessDuplicate(
            UUID sourceId,
            String dedupeKey,
            String method,
            String path,
            String query,
            String headers,
            byte[] body,
            String contentType,
            boolean verified);

    /** The id of the source's event with this dedupe key, without loading the event. */
    @Query("select e.id from Event e where e.source.id = :sourceId and e.dedupeKey = :dedupeKey")
    Optional<UUID> findIdByDedupeKey(UUID sourceId, String dedupeKey);
}
