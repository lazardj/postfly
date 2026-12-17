package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.bodyOf;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * The requests that send something again, as the web app sends them with the admin signed in, and
 * the rows that the tests of those requests need.
 */
final class RedeliveryApi {

    static final String NO_SUCH_EVENT = "There is no event with this id.";
    static final String NO_SUCH_DELIVERY = "There is no delivery with this id.";
    static final String NOTHING_AT_THIS_URL = "The API has nothing at this URL.";
    static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    /** The fields of a delivery in an answer, in their order. */
    static final String[] FIELDS_OF_A_DELIVERY = {
        "id",
        "connectionId",
        "destinationId",
        "state",
        "origin",
        "replayOf",
        "attemptCount",
        "nextAttemptAt",
        "lastStatus",
        "lastError",
        "createdAt",
        "updatedAt",
        "attempts"
    };

    private final MockMvcTester mvc;
    private final Cookie session;
    private final JdbcClient jdbc;

    RedeliveryApi(MockMvcTester mvc, Cookie session, JdbcClient jdbc) {
        this.mvc = mvc;
        this.session = session;
        this.jdbc = jdbc;
    }

    // Requests

    /**
     * @param body the JSON to send, or {@code null} for a request without a body
     */
    MvcTestResult replay(Object eventId, String body) {
        return post("/api/events/" + eventId + "/replay", body);
    }

    /** The new deliveries of a replay that must be answered. */
    List<JsonNode> replayed(Object eventId, String body) {
        MvcTestResult result = replay(eventId, body);
        assertThat(result).as("the event is replayed").hasStatus(HttpStatus.OK);
        List<JsonNode> deliveries = new ArrayList<>();
        bodyOf(result).get("deliveries").forEach(deliveries::add);
        return deliveries;
    }

    MvcTestResult retry(Object deliveryId) {
        return retry(deliveryId, null);
    }

    MvcTestResult retry(Object deliveryId, String body) {
        return post("/api/deliveries/" + deliveryId + "/retry", body);
    }

    /** The new delivery of a retry that must be answered. */
    JsonNode retried(Object deliveryId) {
        MvcTestResult result = retry(deliveryId);
        assertThat(result).as("the delivery is retried").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    MvcTestResult bulkRetry(String body) {
        return post("/api/deliveries/bulk-retry", body);
    }

    /** How many deliveries a bulk retry retried that must be answered. */
    int bulkRetried(String body) {
        MvcTestResult result = bulkRetry(body);
        assertThat(result).as("the bulk retry is answered").hasStatus(HttpStatus.OK);
        return bodyOf(result).get("retried").intValue();
    }

    private MvcTestResult post(String uri, String body) {
        MockMvcTester.MockMvcRequestBuilder request =
                TestAdmin.signedIn(mvc.post().uri(uri), session);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    // Rows

    /**
     * Stores a delivery of the event through the connection, in the state, as the worker would have
     * left it.
     */
    UUID delivery(UUID eventId, Connection connection, String state) {
        boolean waits = state.equals("PENDING") || state.equals("RETRYING");
        boolean tried = !state.equals("PENDING") && !state.equals("FILTERED");
        Integer lastStatus = null;
        if (tried) {
            lastStatus = state.equals("SUCCEEDED") ? 200 : 500;
        }
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, attempt_count,
                           next_attempt_at, locked_until, last_status)
                        VALUES
                          (?, ?, ?, ?, ?,
                           CASE WHEN ? THEN now() END,
                           CASE WHEN ? THEN now() + interval '1 minute' END,
                           ?)
                        RETURNING id
                        """)
                .params(
                        eventId,
                        connection.getId(),
                        connection.getDestination().getId(),
                        state,
                        tried ? 1 : 0,
                        waits,
                        state.equals("IN_FLIGHT"),
                        lastStatus)
                .query(UUID.class)
                .single();
    }

    /** Stores a delivery that failed for good at that moment, after three attempts. */
    UUID failed(UUID eventId, Connection connection, Instant failedAt) {
        UUID id =
                jdbc.sql(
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
                                failedAt.minusSeconds(60).atOffset(ZoneOffset.UTC),
                                failedAt.atOffset(ZoneOffset.UTC))
                        .query(UUID.class)
                        .single();
        for (int number = 1; number <= 3; number++) {
            jdbc.sql(
                            """
                            INSERT INTO delivery_attempts
                              (delivery_id, attempt_number, status_code, duration_ms,
                               response_snippet)
                            VALUES (?, ?, 500, 12, 'no')
                            """)
                    .params(id, number)
                    .update();
        }
        return id;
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

    /** The delivery's row as the database has it right now. */
    Map<String, Object> row(Object id) {
        return jdbc.sql("SELECT * FROM deliveries WHERE id = ?")
                .param(UUID.fromString(id.toString()))
                .query()
                .singleRow();
    }

    /** Every delivery and every attempt that there is, as the database has them right now. */
    List<Map<String, Object>> history() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.addAll(jdbc.sql("SELECT * FROM deliveries ORDER BY id").query().listOfRows());
        rows.addAll(jdbc.sql("SELECT * FROM delivery_attempts ORDER BY id").query().listOfRows());
        return rows;
    }

    /** The ids of the deliveries of an event, the oldest first. */
    List<UUID> deliveriesOf(UUID eventId) {
        return jdbc.sql("SELECT id FROM deliveries WHERE event_id = ? ORDER BY id")
                .param(eventId)
                .query(UUID.class)
                .list();
    }

    /** The ids of the deliveries that repeat the delivery, the oldest first. */
    List<UUID> repeatsOf(UUID deliveryId) {
        return jdbc.sql("SELECT id FROM deliveries WHERE replay_of = ? ORDER BY id")
                .param(deliveryId)
                .query(UUID.class)
                .list();
    }

    long deliveries() {
        return jdbc.sql("SELECT count(*) FROM deliveries").query(Long.class).single();
    }

    long attempts() {
        return jdbc.sql("SELECT count(*) FROM delivery_attempts").query(Long.class).single();
    }
}
