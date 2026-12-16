package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.io.UnsupportedEncodingException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * For tests of the API that need someone signed in. The admin is created and signed in over HTTP,
 * as the web app does it, so that a test goes through the same checks as a browser.
 */
public final class TestAdmin {

    public static final String EMAIL = "admin@example.test";
    public static final String PASSWORD = "a password of the tests only";

    /** Any value does, as long as the cookie and the header agree. */
    public static final String CSRF_TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e";

    private TestAdmin() {}

    /**
     * Creates the admin of an instance that has none yet, by the setup of the web UI.
     *
     * @return the cookie of the session that the setup starts
     */
    public static Cookie setUp(MockMvcTester mvc) {
        MvcTestResult result =
                withCsrfToken(mvc.post().uri("/api/auth/setup"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                "{\"email\": \"%s\", \"password\": \"%s\"}"
                                        .formatted(EMAIL, PASSWORD))
                        .exchange();
        assertThat(result).as("the instance had no admin yet").hasStatus(HttpStatus.CREATED);
        Cookie session = result.getResponse().getCookie("postfly_session");
        assertThat(session).as("the setup signs the admin in").isNotNull();
        return new Cookie("postfly_session", session.getValue());
    }

    /**
     * Creates an API key, as the admin does in the web app.
     *
     * @param session the cookie of the admin's session, as {@link #setUp} returns it
     * @return the key, to send as {@code Authorization: Bearer <key>}
     */
    public static String createKey(MockMvcTester mvc, Cookie session) {
        MvcTestResult result =
                signedIn(mvc.post().uri("/api/api-keys"), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"a key of the tests\"}")
                        .exchange();
        assertThat(result).as("the admin can create a key").hasStatus(HttpStatus.CREATED);
        try {
            return JsonMapper.shared()
                    .readTree(result.getResponse().getContentAsString())
                    .get("key")
                    .asString();
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    /** A request as the web app sends it while the admin is signed in. */
    public static MockMvcTester.MockMvcRequestBuilder signedIn(
            MockMvcTester.MockMvcRequestBuilder request, Cookie session) {
        return withCsrfToken(request.cookie(session));
    }

    /** A request with its CSRF token: in the cookie, and sent back in the header. */
    public static MockMvcTester.MockMvcRequestBuilder withCsrfToken(
            MockMvcTester.MockMvcRequestBuilder request) {
        return request.cookie(new Cookie("XSRF-TOKEN", CSRF_TOKEN))
                .header("X-XSRF-TOKEN", CSRF_TOKEN);
    }
}
