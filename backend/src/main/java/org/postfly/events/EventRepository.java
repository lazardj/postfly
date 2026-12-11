package org.postfly.events;

import java.util.Optional;
import java.util.UUID;
import org.postfly.common.Columns;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class EventRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    EventRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Stores the event, unless the source already has an event with the same dedupe key. Events
     * without a dedupe key are always stored.
     *
     * @return the stored event, or empty if it is a duplicate. {@link #findIdByDedupeKey} then
     *     gives the event that was stored first.
     */
    public Optional<Event> insert(NewEvent event) {
        // Only the generated columns come back, so the body does not cross the wire twice.
        return jdbc.sql(
                        """
                        INSERT INTO events
                          (source_id, dedupe_key, method, path, query, headers, body,
                           content_type, verified)
                        VALUES
                          (:sourceId, :dedupeKey, :method, :path, :query,
                           CAST(:headers AS jsonb), :body, :contentType, :verified)
                        ON CONFLICT (source_id, dedupe_key) WHERE dedupe_key IS NOT NULL
                        DO NOTHING
                        RETURNING id, received_at
                        """)
                .param("sourceId", event.sourceId())
                .param("dedupeKey", event.dedupeKey())
                .param("method", event.method())
                .param("path", event.path())
                .param("query", event.query())
                .param("headers", Columns.headersJsonb(event.headers()))
                .param("body", event.body())
                .param("contentType", event.contentType())
                .param("verified", event.verified())
                .query((rs, rowNum) ->
                        new Event(
                                Columns.uuid(rs, "id"),
                                event.sourceId(),
                                event.dedupeKey(),
                                event.method(),
                                event.path(),
                                event.query(),
                                event.headers(),
                                event.body(),
                                event.contentType(),
                                event.verified(),
                                Columns.instant(rs, "received_at")))
                .optional();
    }

    public Optional<Event> findById(UUID id) {
        return jdbc.sql("SELECT * FROM events WHERE id = :id")
                .param("id", id)
                .query((rs, rowNum) ->
                        new Event(
                                Columns.uuid(rs, "id"),
                                Columns.uuid(rs, "source_id"),
                                rs.getString("dedupe_key"),
                                rs.getString("method"),
                                rs.getString("path"),
                                rs.getString("query"),
                                Columns.headers(rs, "headers", json),
                                rs.getBytes("body"),
                                rs.getString("content_type"),
                                rs.getBoolean("verified"),
                                Columns.instant(rs, "received_at")))
                .optional();
    }

    /** The id of the source's event with this dedupe key, without loading the event. */
    public Optional<UUID> findIdByDedupeKey(UUID sourceId, String dedupeKey) {
        return jdbc.sql(
                        """
                        SELECT id FROM events
                        WHERE source_id = :sourceId AND dedupe_key = :dedupeKey
                        """)
                .param("sourceId", sourceId)
                .param("dedupeKey", dedupeKey)
                .query(UUID.class)
                .optional();
    }
}
