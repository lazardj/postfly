package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.RawHttp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The rules of each of the three kinds of URL, and the form in which the API says no. */
@IntegrationTest
class ApiSecurityTests {

    private static final String TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e";

    private static final String UNAUTHENTICATED =
            """
            {"error": {
              "code": "unauthenticated",
              "message": "Sign in to use the API.",
              "details": {}
            }}
            """;

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @ParameterizedTest
    @CsvSource({
        "GET, /api",
        "GET, /api/",
        "GET, /api/sources",
        "GET, /api/events?state=FAILED",
        "GET, /api/does-not-exist",
        "GET, /api/auth",
        "GET, /api/auth/login/more",
        "GET, /api/auth/logout/more",
        "GET, /api/auth/other",
        "GET, /api/auth/session/more",
        "GET, /api/auth/setup/more",
        "GET, /api/auth/session.json",
        "GET, /api/auth/session/",
        "GET, /api/auth/setup/",
        "POST, /api/sources",
        "PUT, /api/sources/0193a6b2-7c1e-7000-8000-000000000001",
        "PATCH, /api/sources/0193a6b2-7c1e-7000-8000-000000000001",
        "DELETE, /api/sources/0193a6b2-7c1e-7000-8000-000000000001",
        "POST, /api/auth/other",
        "HEAD, /api/sources",
    })
    void apiAnswersSomeoneWhoIsNotSignedInWith401(String method, String uri) {
        MvcTestResult result = request(method, uri).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        if (!method.equals("HEAD")) {
            assertThat(result).bodyJson().isStrictlyEqualTo(UNAUTHENTICATED);
        }
        assertThat(result.getResponse().getHeaders("WWW-Authenticate"))
                .as("every 401 says how to get in")
                .containsExactly("Bearer");
    }

    /** The same answer whether the URL exists or not: it says nothing about what the API has. */
    @Test
    void refusalDoesNotTellAnUnknownUrlFromAKnownOne() throws Exception {
        MvcTestResult known = mvc.get().uri("/api/sources").exchange();
        MvcTestResult unknown = mvc.get().uri("/api/does-not-exist").exchange();

        assertThat(unknown.getResponse().getStatus()).isEqualTo(known.getResponse().getStatus());
        assertThat(unknown.getResponse().getContentAsString())
                .isEqualTo(known.getResponse().getContentAsString());
    }

    @ParameterizedTest
    @CsvSource({"POST, /api/sources", "DELETE, /api/sources/1", "PUT, /api/x", "PATCH, /api/x"})
    void changeWithoutACsrfTokenIsRefusedBeforeAnythingElse(String method, String uri) {
        assertThat(mvc.method(HttpMethod.valueOf(method)).uri(uri))
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/sources", "/api/auth/session", "/api/does-not-exist"})
    void readingNeedsNoCsrfToken(String uri) {
        assertThat(mvc.get().uri(uri).exchange().getResponse().getStatus()).isNotEqualTo(403);
        assertThat(mvc.head().uri(uri).exchange().getResponse().getStatus()).isNotEqualTo(403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/does-not-exist", "/api/auth", "/api/auth/session/more", "/api"})
    @WithMockUser
    void urlThatTheApiDoesNotHaveIs404ForSomeoneSignedIn(String uri) {
        assertThat(mvc.get().uri(uri))
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {
                          "code": "not_found",
                          "message": "The API has nothing at this URL.",
                          "details": {}
                        }}
                        """);
    }

    @Test
    @WithMockUser
    void changeAtAUrlThatTheApiDoesNotHaveIs404ForSomeoneSignedIn() {
        assertThat(request("POST", "/api/does-not-exist"))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("not_found");
    }

    @Test
    void answersOfTheApiAreNotKeptByABrowserOrAProxy() {
        MvcTestResult result = mvc.get().uri("/api/sources").exchange();

        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    // No servlet session

    /**
     * Spring Security would keep the CSRF token and the page that someone asked for in a servlet
     * session. Such a session is lost at a restart and is unknown to a second instance.
     */
    @ParameterizedTest
    @CsvSource({
        "GET, /api/sources, text/html",
        "GET, /api/auth/session, application/json",
        "POST, /api/sources, application/json",
        "POST, /api/auth/setup, application/json",
        "GET, /, text/html",
        "GET, /events, text/html",
        "POST, /, text/html",
        "GET, /actuator/env, text/html",
        "GET, /actuator/health, application/json",
        "POST, /in/no-such-source, application/json",
        "GET, /logout, text/html",
        "POST, /logout, text/html",
        "GET, /login, text/html",
    })
    void noRequestStartsAServletSession(String method, String uri, String accept) {
        MvcTestResult result =
                mvc.method(HttpMethod.valueOf(method)).uri(uri).accept(accept).exchange();

        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(cookie -> cookie.startsWith("JSESSIONID"));
    }

    // Outside the API

    /**
     * Some of these answers are files that a proxy may keep and hand to other visitors. A cookie on
     * one of them would give every visitor the same CSRF token.
     */
    @ParameterizedTest
    @CsvSource({
        "GET, /",
        "GET, /events",
        "GET, /_next/static/chunks/app.js",
        "GET, /brand/logo.svg",
        "GET, /does-not-exist",
        "GET, /actuator/health",
        "GET, /actuator/env",
        "POST, /in/no-such-source",
        "GET, /in/no-such-source",
    })
    void onlyTheApiSetsACookie(String method, String uri) {
        MvcTestResult result = mvc.method(HttpMethod.valueOf(method)).uri(uri).exchange();

        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    /** Nothing outside the API and the ingest URL changes anything. If that changes, it is safe. */
    @ParameterizedTest
    @CsvSource({"POST, /", "POST, /events", "DELETE, /events", "POST, /actuator/health"})
    void changeOutsideTheApiNeedsACsrfTokenToo(String method, String uri) {
        assertThat(mvc.method(HttpMethod.valueOf(method)).uri(uri)).hasStatus(HttpStatus.FORBIDDEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/logout", "/login", "/login?logout", "/login?error"})
    void springSecuritysOwnPagesDoNotExist(String uri) {
        assertThat(mvc.get().uri(uri))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyText()
                .doesNotContain("<form");
    }

    /**
     * Spring Security's own sign-out would answer here, and send the browser on to a login page.
     * Outside the API a token is accepted only in its masked form, so this request sends that.
     *
     * <p>Spring Security's test helper {@code csrf()} is not used: it swaps the token store of the
     * application that all tests share for one that keeps tokens in a servlet session.
     */
    @Test
    void springSecuritysOwnSignOutIsOff() {
        MvcTestResult result =
                mvc.post()
                        .uri("/logout")
                        .cookie(new Cookie("XSRF-TOKEN", TOKEN))
                        .header("X-XSRF-TOKEN", masked(TOKEN))
                        .exchange();

        assertThat(result.getResponse().getStatus())
                .as("the token was accepted, and no filter of Spring Security answered")
                .isIn(404, 405);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isNull();
    }

    /**
     * The token as a page that the server renders would carry it: random bytes, followed by the
     * token combined with them. Zeros are as good as random bytes here.
     */
    private static String masked(String token) {
        byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
        byte[] masked = new byte[bytes.length * 2];
        System.arraycopy(bytes, 0, masked, bytes.length, bytes.length);
        return Base64.getUrlEncoder().encodeToString(masked);
    }

    // Spellings of a URL

    /**
     * Each line is sent as it is, through the real server. A URL must not reach the API by a
     * spelling that the rules for the API do not see: the rules and the controllers have to read a
     * URL the same way.
     */
    @ParameterizedTest
    @CsvSource({
        // An encoded letter is still the letter.
        "/%61pi/sources, 401",
        "/api/%73ources, 401",
        "/%61%70%69/sources, 401",
        "/api/auth/%73ession, 200",
        "/%61pi/auth/session, 200",
        // Not the public URL, so it needs a sign-in like the rest.
        "/api/auth/session/, 401",
        "/api/auth/session/x, 401",
        "/api/auth/session.json, 401",
        "/api/auth/Session, 401",
        // Spellings that no honest client uses are refused before any rule is asked.
        "/api//sources, 400",
        "//api/sources, 400",
        "/api/../api/sources, 400",
        "/api/auth/session/../../sources, 400",
        "/api/auth/%2e%2e/sources, 400",
        "/api/sources;x=y, 400",
        "/api/auth/session;x=y, 400",
        "/api%2Fsources, 400",
        "/api/auth%2Fsession, 400",
        "/api/auth/session%00, 400",
        "/api/auth/session%0a, 400",
        // Another case is another URL: not the API, and the web UI has no such page.
        "/API/sources, 404",
        "/Api/auth/session, 404",
    })
    void urlReachesTheApiOnlyBySpellingsThatItsRulesSee(String uri, int status) throws Exception {
        RawHttp.Response response =
                RawHttp.send(
                        port,
                        RawHttp.bytes(
                                "GET %s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n"
                                        .formatted(uri)));

        assertThat(response.status()).isEqualTo(status);
        if (status == 401) {
            assertThat(response.text()).contains("\"code\":\"unauthenticated\"");
        }
        if (status != 200) {
            assertThat(response.text()).doesNotContain("setupRequired");
        }
    }

    /** A webhook sender has no CSRF token and needs none. */
    @Test
    void ingestUrlNeedsNoCsrfToken() {
        assertThat(mvc.post().uri("/in/no-such-source").content("{}"))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("source_not_found");
    }

    /** The request of a browser that sends its CSRF token back, as the web app does. */
    private MockMvcTester.MockMvcRequestBuilder request(String method, String uri) {
        return mvc.method(HttpMethod.valueOf(method))
                .uri(uri)
                .cookie(new Cookie("XSRF-TOKEN", TOKEN))
                .header("X-XSRF-TOKEN", TOKEN);
    }
}
