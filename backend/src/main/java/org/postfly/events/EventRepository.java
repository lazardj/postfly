package org.postfly.events;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.HeadersConverter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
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

    /**
     * One page of a list of events, as the places of its events in the list: the newest first, and
     * of two that were received at the same moment the one with the larger id first. {@link
     * EventService#page} is the one to call.
     *
     * <p>Every limit but the last can be {@code null}, and then it does not limit. This is SQL,
     * because it looks into the headers, which are JSON, and compares a pair of values with the
     * place where the page before ended.
     *
     * <p>Only the limits by time and by source have an index to go by. A search reads the events
     * that the other limits leave, the newest first, until it has a page: a search for something
     * that no event has reads them all. So does a limit by a state that few deliveries are in.
     *
     * @param sourceId for the events of this source
     * @param since for the events that were received at this moment or later
     * @param until for the events that were received before this moment
     * @param state for the events that have a delivery in this state
     * @param search for the events with this dedupe key, or with a header of exactly this value
     * @param searchedId what is searched for, if it is an id: for the event with this id too
     * @param afterTime the time of the last event of the page before
     * @param afterId the id of that event
     * @param limit how many events at most
     */
    @Query(
            value =
                    """
                    SELECT e.id AS "id", e.received_at AS "receivedAt"
                    FROM events e
                    WHERE (CAST(:sourceId AS uuid) IS NULL OR e.source_id = :sourceId)
                      AND (CAST(:since AS timestamptz) IS NULL OR e.received_at >= :since)
                      AND (CAST(:until AS timestamptz) IS NULL OR e.received_at < :until)
                      AND (CAST(:state AS text) IS NULL
                           OR EXISTS (
                             SELECT 1 FROM deliveries d
                             WHERE d.event_id = e.id AND d.state = :state))
                      AND (CAST(:search AS text) IS NULL
                           OR e.id = CAST(:searchedId AS uuid)
                           OR e.dedupe_key = :search
                           OR EXISTS (
                             SELECT 1 FROM jsonb_array_elements(e.headers) AS header (pair)
                             WHERE header.pair ->> 1 = :search))
                      AND (CAST(:afterTime AS timestamptz) IS NULL
                           OR (e.received_at, e.id)
                              < (CAST(:afterTime AS timestamptz), CAST(:afterId AS uuid)))
                    ORDER BY e.received_at DESC, e.id DESC
                    LIMIT :limit
                    """,
            nativeQuery = true)
    List<EventPlace> findPage(
            UUID sourceId,
            Instant since,
            Instant until,
            String state,
            String search,
            UUID searchedId,
            Instant afterTime,
            UUID afterId,
            int limit);

    /**
     * The events with these ids, without their headers and bodies, in no particular order. The size
     * of a body is asked of the database, which knows it without reading the body. It is asked in
     * the database's own words ({@code sql}), because Hibernate's {@code octet_length} takes text
     * only.
     */
    @Query(
            """
            select new org.postfly.events.EventSummary(
                e.id, e.source.id, e.dedupeKey, e.method, e.path, e.query, e.contentType,
                cast(sql('octet_length(?)', e.body) as Integer), e.verified, e.receivedAt)
            from Event e
            where e.id in :ids
            """)
    List<EventSummary> findSummaries(Collection<UUID> ids);

    /** The headers of an event, without its body. */
    @Query("select new org.postfly.events.EventHeaders(e.headers) from Event e where e.id = :id")
    Optional<EventHeaders> findHeaders(UUID id);

    /** The id of the source of an event, without loading the event. */
    @Query("select e.source.id from Event e where e.id = :id")
    Optional<UUID> findSourceId(UUID id);

    /**
     * Whether the event exists. If it does, it cannot be deleted until the calling transaction
     * ends, so that deliveries of it can be stored in that transaction.
     */
    default boolean lockIfPresent(UUID id) {
        return lock(id).isPresent();
    }

    /** The statement behind {@link #lockIfPresent}, which is the one to call. */
    @Query(value = "SELECT id FROM events WHERE id = :id FOR KEY SHARE", nativeQuery = true)
    Optional<UUID> lock(UUID id);

    /** The body of an event, without the rest of it. */
    @Query(
            """
            select new org.postfly.events.EventBody(e.body, e.contentType)
            from Event e
            where e.id = :id
            """)
    Optional<EventBody> findBody(UUID id);

    /**
     * The events that were received before the moment, the oldest first, with their sources. No row
     * is locked: this says what to lock, so that the sources can be locked before the events.
     *
     * @param limit how many events at most
     */
    @Query(
            value =
                    """
                    SELECT e.id AS "id", e.source_id AS "sourceId"
                    FROM events e
                    WHERE e.received_at < :before
                    ORDER BY e.received_at
                    LIMIT :limit
                    """,
            nativeQuery = true)
    List<EventOfSource> findReceivedBefore(Instant before, int limit);

    /**
     * How many events each source received in each part of a period. A part without an event of a
     * source has no row for it.
     *
     * <p>This is SQL, because JPA cannot put a moment into one of several parts of a period. It
     * reads the events of the period by their time, through the index {@code events_time} or {@code
     * events_source_time}, so it costs by what arrived in the period.
     *
     * @param bounds where the parts of the period begin, the earliest first, and where the last one
     *     ends. The first part is number 1.
     * @param since the first of the bounds
     * @param until the last of them
     */
    @Query(
            value =
                    """
                    SELECT width_bucket(e.received_at, CAST(:bounds AS timestamptz[])) AS "part",
                           e.source_id AS "sourceId",
                           count(*) AS "count"
                    FROM events e
                    WHERE e.received_at >= :since AND e.received_at < :until
                    GROUP BY 1, 2
                    """,
            nativeQuery = true)
    List<EventCount> countBySourceInParts(Instant[] bounds, Instant since, Instant until);

    /**
     * Locks the events with these ids for deleting them, until the calling transaction ends. An
     * event that something else holds is left out, and not waited for: a replay that stores
     * deliveries of it, a retry, or the deletion of its source.
     *
     * @return the ids of the events that are now locked
     */
    default List<UUID> lockForDeletion(Collection<UUID> ids) {
        return ids.isEmpty() ? List.of() : lockForUpdateSkipLocked(ids);
    }

    /** The statement behind {@link #lockForDeletion}, which is the one to call. */
    @Query(
            value =
                    """
                    SELECT id FROM events WHERE id IN (:ids)
                    ORDER BY id
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true)
    List<UUID> lockForUpdateSkipLocked(Collection<UUID> ids);

    /**
     * Deletes the events with their deliveries and the attempts of those. This is one statement,
     * and the database takes the deliveries and the attempts with the events.
     *
     * @return how many events were deleted
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from Event e where e.id in :ids")
    int deleteWithIds(Collection<UUID> ids);
}
