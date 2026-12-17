package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.bodyOf;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.postfly.TestAdmin;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/**
 * The requests to the connections of the API as the web app sends them, with the admin signed in,
 * and what the tests of those requests look at afterwards.
 */
final class ConnectionApi {

    static final String NEW_FIELD_NOT_TAKEN =
            "The request has a field that this URL does not take. It takes: destinationId,"
                    + " enabled, filterRules, name, retryPolicy, sourceId.";

    static final String CHANGED_FIELD_NOT_TAKEN =
            "The request has a field that this URL does not take. It takes: enabled, filterRules,"
                    + " name, retryPolicy.";

    static final String NO_SUCH_CONNECTION = "There is no connection with this id.";
    static final String NOTHING_AT_THIS_URL = "The API has nothing at this URL.";

    /** The retry policy of a connection that sets none, as an answer has it. */
    static final String DEFAULT_POLICY =
            """
            {"maxAttempts": 8, "schedule": ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
             "jitter": 0.2, "retryOn4xx": false}
            """;

    private final MockMvcTester mvc;
    private final Cookie session;
    private final JdbcClient jdbc;

    ConnectionApi(MockMvcTester mvc, Cookie session, JdbcClient jdbc) {
        this.mvc = mvc;
        this.session = session;
        this.jdbc = jdbc;
    }

    /** The body for a new connection from the source to the destination, with nothing else. */
    static String between(Object sourceId, Object destinationId) {
        return "{\"sourceId\": \"%s\", \"destinationId\": \"%s\"}"
                .formatted(sourceId, destinationId);
    }

    /**
     * The body for a new connection from the source to the destination.
     *
     * @param more the other fields, as they stand in a JSON object: {@code "name": "a"}
     */
    static String between(Object sourceId, Object destinationId, String more) {
        return "{\"sourceId\": \"%s\", \"destinationId\": \"%s\", %s}"
                .formatted(sourceId, destinationId, more);
    }

    MvcTestResult create(String body) {
        return TestAdmin.signedIn(mvc.post().uri("/api/connections"), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Creates a connection that must be created, and returns the answer. */
    JsonNode created(String body) {
        MvcTestResult result = create(body);
        assertThat(result).as("the connection is created").hasStatus(HttpStatus.CREATED);
        return bodyOf(result);
    }

    MvcTestResult change(Object id, String body) {
        return TestAdmin.signedIn(mvc.patch().uri("/api/connections/" + id), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Changes a connection that must take the change, and returns the answer. */
    JsonNode changed(Object id, String body) {
        MvcTestResult result = change(id, body);
        assertThat(result).as("the connection is changed").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    MvcTestResult get(Object id) {
        return mvc.get().uri("/api/connections/" + id).cookie(session).exchange();
    }

    MvcTestResult list() {
        return list("");
    }

    /**
     * @param query the query string with its question mark, or an empty text
     */
    MvcTestResult list(String query) {
        return mvc.get().uri("/api/connections" + query).cookie(session).exchange();
    }

    /** The connections of a list that must be answered. */
    JsonNode listed(String query) {
        MvcTestResult result = list(query);
        assertThat(result).as("the list is answered").hasStatus(HttpStatus.OK);
        return bodyOf(result).get("items");
    }

    MvcTestResult delete(Object id) {
        return TestAdmin.signedIn(mvc.delete().uri("/api/connections/" + id), session).exchange();
    }

    /**
     * Sends a webhook to the URL of a source, which must take it.
     *
     * @param headers names and values in turn
     * @return the id of the event
     */
    UUID webhook(String slug, String body, String... headers) {
        MockMvcTester.MockMvcRequestBuilder request =
                mvc.post().uri("/in/" + slug).contentType(MediaType.APPLICATION_JSON).content(body);
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        MvcTestResult result = request.exchange();
        assertThat(result).as("the webhook is taken").hasStatus(HttpStatus.OK);
        return UUID.fromString(bodyOf(result).get("id").asString());
    }

    /**
     * The row of a connection, in a form that two reads of the same row give as equal values: the
     * rules and the policy as text.
     */
    Map<String, Object> row(Object id) {
        return jdbc.sql(
                        """
                        SELECT id, source_id, destination_id, name,
                               filter_rules::text AS filter_rules,
                               retry_policy::text AS retry_policy, enabled, created_at, updated_at
                        FROM connections
                        WHERE id = ?
                        """)
                .param(UUID.fromString(id.toString()))
                .query()
                .singleRow();
    }

    long rows() {
        return jdbc.sql("SELECT count(*) FROM connections").query(Long.class).single();
    }

    /** The states of the deliveries through a connection, oldest first. */
    List<String> deliveries(Object connectionId) {
        return jdbc.sql("SELECT state FROM deliveries WHERE connection_id = ? ORDER BY id")
                .param(UUID.fromString(connectionId.toString()))
                .query(String.class)
                .list();
    }

    /** The id of the one delivery of an event through a connection. */
    UUID delivery(UUID eventId, Object connectionId) {
        return jdbc.sql("SELECT id FROM deliveries WHERE event_id = ? AND connection_id = ?")
                .params(eventId, UUID.fromString(connectionId.toString()))
                .query(UUID.class)
                .single();
    }
}
