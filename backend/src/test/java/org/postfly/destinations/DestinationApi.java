package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.bodyOf;

import jakarta.servlet.http.Cookie;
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
 * The requests to the destinations of the API as the web app sends them, with the admin signed in,
 * and what the tests of those requests look at afterwards.
 */
final class DestinationApi {

    static final String FIELD_NOT_TAKEN =
            "The request has a field that this URL does not take. It takes: headers,"
                    + " maxConcurrency, name, paused, signingSecret, timeoutMs, url.";

    static final String NO_SUCH_DESTINATION = "There is no destination with this id.";
    static final String NOTHING_AT_THIS_URL = "The API has nothing at this URL.";
    static final String NO_FIELDS = "This URL takes no fields.";

    private final MockMvcTester mvc;
    private final Cookie session;
    private final JdbcClient jdbc;

    DestinationApi(MockMvcTester mvc, Cookie session, JdbcClient jdbc) {
        this.mvc = mvc;
        this.session = session;
        this.jdbc = jdbc;
    }

    MvcTestResult create(String body) {
        return TestAdmin.signedIn(mvc.post().uri("/api/destinations"), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Creates a destination that must be created, and returns the answer. */
    JsonNode created(String body) {
        MvcTestResult result = create(body);
        assertThat(result).as("the destination is created").hasStatus(HttpStatus.CREATED);
        return bodyOf(result);
    }

    MvcTestResult change(Object id, String body) {
        return TestAdmin.signedIn(mvc.patch().uri("/api/destinations/" + id), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Changes a destination that must take the change, and returns the answer. */
    JsonNode changed(Object id, String body) {
        MvcTestResult result = change(id, body);
        assertThat(result).as("the destination is changed").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    MvcTestResult get(Object id) {
        return mvc.get().uri("/api/destinations/" + id).cookie(session).exchange();
    }

    MvcTestResult list() {
        return mvc.get().uri("/api/destinations").cookie(session).exchange();
    }

    MvcTestResult delete(Object id) {
        return TestAdmin.signedIn(mvc.delete().uri("/api/destinations/" + id), session).exchange();
    }

    /**
     * Asks for something to be done with a destination, without a body.
     *
     * @param what {@code pause}, {@code resume} or {@code test}
     */
    MvcTestResult post(Object id, String what) {
        return TestAdmin.signedIn(
                        mvc.post().uri("/api/destinations/%s/%s".formatted(id, what)), session)
                .exchange();
    }

    MvcTestResult post(Object id, String what, String body) {
        return TestAdmin.signedIn(
                        mvc.post().uri("/api/destinations/%s/%s".formatted(id, what)), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Sends a test request to a destination that must be there, and returns the answer. */
    JsonNode tested(Object id) {
        MvcTestResult result = post(id, "test");
        assertThat(result).as("the test is made").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    /**
     * The row of a destination, in a form that two reads of the same row give as equal values: what
     * is encrypted in hex.
     */
    Map<String, Object> row(Object id) {
        return jdbc.sql(
                        """
                        SELECT id, name, url, encode(headers_enc, 'hex') AS headers_enc,
                               encode(signing_secret_enc, 'hex') AS signing_secret_enc,
                               timeout_ms, max_concurrency, paused, created_at, updated_at
                        FROM destinations
                        WHERE id = ?
                        """)
                .param(UUID.fromString(id.toString()))
                .query()
                .singleRow();
    }

    long rows() {
        return jdbc.sql("SELECT count(*) FROM destinations").query(Long.class).single();
    }
}
