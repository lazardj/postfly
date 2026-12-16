package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.postfly.TestAdmin;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The requests to the sources of the API as the web app sends them, with the admin signed in, and
 * what the tests of those requests look at afterwards.
 */
final class SourceApi {

    static final String FIELD_NOT_TAKEN =
            "The request has a field that this URL does not take. It takes: dedupeHeader,"
                    + " dedupeMode, enabled, name, secret, slug, verifier, verifierConfig.";

    private static final JsonMapper JSON = JsonMapper.shared();

    private final MockMvcTester mvc;
    private final Cookie session;
    private final JdbcClient jdbc;

    SourceApi(MockMvcTester mvc, Cookie session, JdbcClient jdbc) {
        this.mvc = mvc;
        this.session = session;
        this.jdbc = jdbc;
    }

    MvcTestResult create(String body) {
        return TestAdmin.signedIn(mvc.post().uri("/api/sources"), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Creates a source that must be created, and returns the answer. */
    JsonNode created(String body) {
        MvcTestResult result = create(body);
        assertThat(result).as("the source is created").hasStatus(HttpStatus.CREATED);
        return bodyOf(result);
    }

    MvcTestResult change(Object id, String body) {
        return TestAdmin.signedIn(mvc.patch().uri("/api/sources/" + id), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Changes a source that must take the change, and returns the answer. */
    JsonNode changed(Object id, String body) {
        MvcTestResult result = change(id, body);
        assertThat(result).as("the source is changed").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    MvcTestResult get(Object id) {
        return mvc.get().uri("/api/sources/" + id).cookie(session).exchange();
    }

    MvcTestResult list() {
        return mvc.get().uri("/api/sources").cookie(session).exchange();
    }

    MvcTestResult delete(Object id) {
        return TestAdmin.signedIn(mvc.delete().uri("/api/sources/" + id), session).exchange();
    }

    /** Asks for a new secret, without a body. */
    MvcTestResult rotate(Object id) {
        return TestAdmin.signedIn(
                        mvc.post().uri("/api/sources/%s/rotate-secret".formatted(id)), session)
                .exchange();
    }

    MvcTestResult rotate(Object id, String body) {
        return TestAdmin.signedIn(
                        mvc.post().uri("/api/sources/%s/rotate-secret".formatted(id)), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /**
     * Sends a webhook to the URL of a source.
     *
     * @param headers names and values in turn
     */
    MvcTestResult webhook(String slug, byte[] body, String... headers) {
        MockMvcTester.MockMvcRequestBuilder request =
                mvc.post().uri("/in/" + slug).contentType(MediaType.APPLICATION_JSON).content(body);
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return request.exchange();
    }

    /**
     * The row of a source, in a form that two reads of the same row give as equal values: the
     * options as text, the encrypted secret in hex.
     */
    Map<String, Object> row(Object id) {
        return jdbc.sql(
                        """
                        SELECT id, slug, name, verifier, verifier_config::text AS verifier_config,
                               encode(secret_enc, 'hex') AS secret_enc, dedupe_mode, dedupe_header,
                               enabled, created_at, updated_at
                        FROM sources
                        WHERE id = ?
                        """)
                .param(UUID.fromString(id.toString()))
                .query()
                .singleRow();
    }

    long rows() {
        return jdbc.sql("SELECT count(*) FROM sources").query(Long.class).single();
    }

    long events(Object sourceId) {
        return jdbc.sql("SELECT count(*) FROM events WHERE source_id = ?")
                .param(UUID.fromString(sourceId.toString()))
                .query(Long.class)
                .single();
    }

    static JsonNode bodyOf(MvcTestResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    static String textOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    static String idOf(JsonNode source) {
        return source.get("id").asString();
    }

    /** Checks that a request was refused for a value, with exactly this answer. */
    static void assertRefused(MvcTestResult result, String field, String message) {
        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode expected =
                JSON.createObjectNode()
                        .set(
                                "error",
                                JSON.createObjectNode()
                                        .put("code", "invalid_input")
                                        .put("message", message)
                                        .set(
                                                "details",
                                                field == null
                                                        ? JSON.createObjectNode()
                                                        : JSON.createObjectNode()
                                                                .put("field", field)));
        assertThat(bodyOf(result)).isEqualTo(expected);
    }

    /** Checks that a request was answered with {@code 404} and these words. */
    static void assertNotFound(MvcTestResult result, String message) {
        assertThat(result)
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode error = bodyOf(result).get("error");
        assertThat(error.get("code").asString()).isEqualTo("not_found");
        assertThat(error.get("message").asString()).isEqualTo(message);
        assertThat(error.get("details").isEmpty()).isTrue();
    }

    /**
     * The HMAC-SHA256 of a body in hex, computed by the JDK alone, so that it does not depend on
     * the code under test.
     */
    static String hmacSha256(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }
}
