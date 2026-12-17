package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.bodyOf;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.sources.Source;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/**
 * The requests to the events of the API as the web app sends them, with the admin signed in, and
 * the rows that the tests of those requests need.
 */
final class EventApi {

    static final String NO_SUCH_EVENT = "There is no event with this id.";
    static final String NOTHING_AT_THIS_URL = "The API has nothing at this URL.";

    static final String PARAMETER_NOT_TAKEN =
            "The request has a parameter that this URL does not take. It takes: cursor, from,"
                    + " limit, q, source, state, to.";

    static final String NO_SUCH_STATE =
            "The value of state must be one of PENDING, IN_FLIGHT, RETRYING, SUCCEEDED, FAILED,"
                    + " FILTERED.";

    /** What an event that has no delivery is listed with. */
    static final String NO_DELIVERIES =
            """
            {"total": 0, "pending": 0, "inFlight": 0, "retrying": 0, "succeeded": 0, "failed": 0,
             "filtered": 0}
            """;

    private final MockMvcTester mvc;
    private final Cookie session;
    private final JdbcClient jdbc;
    private final EventRepository events;

    EventApi(MockMvcTester mvc, Cookie session, JdbcClient jdbc, EventRepository events) {
        this.mvc = mvc;
        this.session = session;
        this.jdbc = jdbc;
        this.events = events;
    }

    // Requests

    /**
     * @param query the query string with its question mark, written as it goes over the wire, or an
     *     empty text
     */
    MvcTestResult list(String query) {
        return mvc.get().uri(URI.create("/api/events" + query)).cookie(session).exchange();
    }

    /** The answer to a list that must be answered. */
    JsonNode listed(String query) {
        MvcTestResult result = list(query);
        assertThat(result).as("the list is answered: " + query).hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    /** The ids of the events of a list that must be answered, in its order. */
    List<UUID> ids(String query) {
        List<UUID> ids = new ArrayList<>();
        for (JsonNode item : listed(query).get("items")) {
            ids.add(UUID.fromString(item.get("id").asString()));
        }
        return ids;
    }

    MvcTestResult get(Object id) {
        return mvc.get().uri("/api/events/" + id).cookie(session).exchange();
    }

    /** The answer to reading an event that must be there. */
    JsonNode got(Object id) {
        MvcTestResult result = get(id);
        assertThat(result).as("the event is there").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    MvcTestResult body(Object id) {
        return mvc.get().uri("/api/events/" + id + "/body").cookie(session).exchange();
    }

    // Rows

    /** Stores an event of the source that was received at that moment, with nothing special. */
    UUID stored(Source source, Instant receivedAt) {
        return stored(source, null, List.of(), receivedAt);
    }

    UUID stored(Source source, String dedupeKey, List<Header> headers, Instant receivedAt) {
        return stored(
                new NewEvent(
                        source.getId(),
                        dedupeKey,
                        "POST",
                        "/in/" + source.getSlug(),
                        null,
                        headers,
                        "{}".getBytes(StandardCharsets.UTF_8),
                        "application/json",
                        true),
                receivedAt);
    }

    /**
     * @param receivedAt when the event is to have been received, or {@code null} for now
     */
    UUID stored(NewEvent event, Instant receivedAt) {
        UUID id = events.insertUnlessDuplicate(event).orElseThrow();
        if (receivedAt != null) {
            jdbc.sql("UPDATE events SET received_at = ? WHERE id = ?")
                    .params(receivedAt.atOffset(ZoneOffset.UTC), id)
                    .update();
        }
        return id;
    }

    /**
     * Stores many events of the source at once, a second apart, the first one at the given moment.
     */
    void storedInBulk(Source source, int count, Instant first) {
        jdbc.sql(
                        """
                        INSERT INTO events
                          (source_id, method, path, headers, body, verified, received_at)
                        SELECT ?, 'POST', '/in/bulk', '[]'::jsonb, ''::bytea, true,
                               ?::timestamptz + n * interval '1 second'
                        FROM generate_series(0, ? - 1) AS n
                        """)
                .params(source.getId(), first.atOffset(ZoneOffset.UTC), count)
                .update();
    }

    /** Stores a delivery of the event through the connection, in the state. */
    UUID delivery(UUID eventId, Connection connection, String state) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries (event_id, connection_id, destination_id, state)
                        VALUES (?, ?, ?, ?)
                        RETURNING id
                        """)
                .params(eventId, connection.getId(), connection.getDestination().getId(), state)
                .query(UUID.class)
                .single();
    }

    void delete(UUID eventId) {
        jdbc.sql("DELETE FROM events WHERE id = ?").param(eventId).update();
    }

    long rows() {
        return jdbc.sql("SELECT count(*) FROM events").query(Long.class).single();
    }
}
