package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.bodyOf;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.postfly.TestAdmin;
import org.postfly.connections.Connection;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/**
 * What the tests of the stats share: the request of someone who is signed in, and deliveries as the
 * worker, a retry or a replay would have left them.
 */
final class StatsApi {

    private final MockMvcTester mvc;
    private final Cookie session;
    private final JdbcClient jdbc;

    StatsApi(MockMvcTester mvc, Cookie session, JdbcClient jdbc) {
        this.mvc = mvc;
        this.session = session;
        this.jdbc = jdbc;
    }

    // Requests

    MvcTestResult stats() {
        return TestAdmin.signedIn(mvc.get().uri("/api/stats"), session).exchange();
    }

    /** The stats, which must be answered. */
    JsonNode read() {
        MvcTestResult result = stats();
        assertThat(result).as("the stats are answered").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    /** What the stats say about the queue: pending, in flight, retrying. */
    List<Long> queue() {
        JsonNode queue = read().get("queue");
        return List.of(
                queue.get("pending").longValue(),
                queue.get("inFlight").longValue(),
                queue.get("retrying").longValue());
    }

    /** What the stats say failed at each destination, in the order of the answer. */
    List<JsonNode> failedByDestination() {
        List<JsonNode> rows = new ArrayList<>();
        read().get("failed").get("byDestination").forEach(rows::add);
        return rows;
    }

    /** Retries what failed at the destination, and answers how many deliveries that were. */
    int bulkRetried(UUID destinationId) {
        MvcTestResult result =
                TestAdmin.signedIn(mvc.post().uri("/api/deliveries/bulk-retry"), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destinationId\": \"%s\"}".formatted(destinationId))
                        .exchange();
        assertThat(result).as("the bulk retry is answered").hasStatus(HttpStatus.OK);
        return bodyOf(result).get("retried").intValue();
    }

    // Rows

    /** Stores a delivery of the event through the connection, in the state. */
    UUID delivery(UUID eventId, Connection connection, String state) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, next_attempt_at,
                           locked_until)
                        VALUES
                          (?, ?, ?, ?,
                           CASE WHEN ? THEN now() END,
                           CASE WHEN ? THEN now() + interval '1 minute' END)
                        RETURNING id
                        """)
                .params(
                        eventId,
                        connection.getId(),
                        connection.getDestination().getId(),
                        state,
                        state.equals("PENDING") || state.equals("RETRYING"),
                        state.equals("IN_FLIGHT"))
                .query(UUID.class)
                .single();
    }

    /** Stores a delivery that was created an hour before it failed for good at that moment. */
    UUID failed(UUID eventId, Connection connection, Instant failedAt) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, attempt_count,
                           last_status, created_at, updated_at)
                        VALUES (?, ?, ?, 'FAILED', 3, 500, ?, ?)
                        RETURNING id
                        """)
                .params(
                        eventId,
                        connection.getId(),
                        connection.getDestination().getId(),
                        failedAt.minusSeconds(3600).atOffset(ZoneOffset.UTC),
                        failedAt.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }

    /** Stores a delivery that failed for good a moment ago. */
    UUID failed(UUID eventId, Connection connection) {
        return failed(eventId, connection, Instant.now().minusSeconds(5));
    }

    /**
     * Stores a delivery that repeats another one, as a replay or a retry leaves it.
     *
     * @param origin {@code replay} or {@code manual_retry}
     */
    UUID repeatOf(UUID deliveryId, String origin, String state) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, origin, replay_of,
                           next_attempt_at)
                        SELECT event_id, connection_id, destination_id, ?, ?, id,
                               CASE WHEN ? THEN now() END
                        FROM deliveries WHERE id = ?
                        RETURNING id
                        """)
                .params(state, origin, state.equals("PENDING"), deliveryId)
                .query(UUID.class)
                .single();
    }
}
