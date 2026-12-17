package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * How an API key lets a request in, over HTTP. The API has little yet that a key may ask for, so
 * most of these tests ask for a URL that the API does not have: whoever is let in learns that
 * ({@code 404}), and nobody else does ({@code 401}).
 *
 * <p>These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class ApiKeyAuthenticationTests {

    private static final String NOWHERE = "/api/does-not-exist";
    private static final String INVALID_KEY =
            """
            {"error": {"code": "invalid_api_key", "details": {},
                       "message": "The API key is not valid. It may have been revoked."}}
            """;
    private static final String UNAUTHENTICATED =
            """
            {"error": {"code": "unauthenticated", "message": "Sign in to use the API.",
                       "details": {}}}
            """;

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @Autowired private ApiKeys keys;

    @Autowired private JdbcClient jdbc;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private TestData data;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private Cookie session;
    private UUID keyId;
    private String key;

    @BeforeEach
    void createAKey() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        UUID admin = jdbc.sql("SELECT id FROM users").query(UUID.class).single();
        ApiKeys.Created created = keys.create("ci", admin);
        keyId = created.key().getId();
        key = created.secret();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // A key that is right

    @Test
    void requestWithAKeyIsLetIn() {
        assertThat(mvc.get().uri(NOWHERE).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);

        assertThat(withKey(HttpMethod.GET, NOWHERE, key))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("not_found");
    }

    /**
     * No cookie lets such a request in, so there is nothing for a forged request to ride on, and a
     * program has no CSRF token to send.
     */
    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
    void changeWithAKeyNeedsNoCsrfToken(String method) {
        assertThat(mvc.method(HttpMethod.valueOf(method)).uri(NOWHERE).cookie(session).exchange())
                .as("with the cookie of a session and no token, the change is refused")
                .hasStatus(HttpStatus.FORBIDDEN);

        assertThat(withKey(HttpMethod.valueOf(method), NOWHERE, key))
                .hasStatus(HttpStatus.NOT_FOUND);
    }

    /** The name of the scheme is the same in any case. */
    @ParameterizedTest
    @ValueSource(strings = {"Bearer %s", "bearer %s", "BEARER %s", "Bearer   %s "})
    void keyIsReadFromTheHeaderHoweverTheSchemeIsSpelled(String authorization) {
        MvcTestResult result =
                mvc.get()
                        .uri(NOWHERE)
                        .header(HttpHeaders.AUTHORIZATION, authorization.formatted(key))
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
    }

    /** A key is no user: nobody is signed in, and the answer says so. */
    @Test
    void requestWithAKeyIsARequestOfNoUser() {
        assertThat(withKey(HttpMethod.GET, "/api/auth/session", key))
                .hasStatusOk()
                .bodyJson()
                .isStrictlyEqualTo("{\"setupRequired\": false, \"user\": null}");
    }

    @Test
    void requestWithAKeyStartsNoSession() {
        MvcTestResult result = withKey(HttpMethod.GET, "/api/auth/session", key);

        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(cookie -> cookie.startsWith("postfly_session"));
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single())
                .as("only the session of the admin")
                .isEqualTo(1);
    }

    /**
     * Spring Security takes a request that it finds let in without knowing why for a new sign-in,
     * and hands out a new CSRF token then. A program that keeps cookies would get one with every
     * request.
     */
    @Test
    void requestWithAKeyIsHandedNoNewCsrfToken() {
        MvcTestResult result =
                TestAdmin.withCsrfToken(mvc.get().uri("/api/auth/session"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    @Test
    void useOfAKeyIsNoted() {
        assertThat(lastUsedAt()).isNull();

        withKey(HttpMethod.GET, NOWHERE, key);

        assertThat(lastUsedAt()).isNotNull();
    }

    // A key next to a cookie

    /** The key decides alone. The cookie of a session next to it counts for nothing. */
    @Test
    void keyNextToTheCookieOfASessionMakesItARequestOfTheKey() {
        assertThat(mvc.get().uri("/api/auth/session").cookie(session).exchange())
                .bodyJson()
                .extractingPath("$.user.email")
                .isEqualTo(TestAdmin.EMAIL);

        MvcTestResult result =
                mvc.get()
                        .uri("/api/auth/session")
                        .cookie(session)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.user").isNull();
    }

    @Test
    void wrongKeyNextToTheCookieOfASessionIsRefusedAndTheSessionGoesOn() {
        MvcTestResult result =
                mvc.get()
                        .uri("/api/auth/session")
                        .cookie(session)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ApiKeySecret.create())
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .as("the cookie of the session is not taken away")
                .noneMatch(cookie -> cookie.startsWith("postfly_session"));
        assertThat(mvc.get().uri("/api/auth/session").cookie(session).exchange())
                .bodyJson()
                .extractingPath("$.user.email")
                .isEqualTo(TestAdmin.EMAIL);
    }

    /**
     * A proxy in front of Postfly may ask for a password of its own and pass that header on. It is
     * no key, so the request is the one of the browser, with everything that this takes.
     */
    @Test
    void headerOfAnotherSchemeLeavesARequestOfABrowserAsItIs() {
        String basic = "Basic YW5hOnNlY3JldA==";

        assertThat(
                        mvc.get()
                                .uri("/api/auth/session")
                                .cookie(session)
                                .header(HttpHeaders.AUTHORIZATION, basic)
                                .exchange())
                .bodyJson()
                .extractingPath("$.user.email")
                .isEqualTo(TestAdmin.EMAIL);
        assertThat(
                        mvc.post()
                                .uri(NOWHERE)
                                .cookie(session)
                                .header(HttpHeaders.AUTHORIZATION, basic)
                                .exchange())
                .as("a change still needs its CSRF token")
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(mvc.get().uri(NOWHERE).header(HttpHeaders.AUTHORIZATION, basic).exchange())
                .as("and without a sign-in it lets nobody in")
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .isStrictlyEqualTo(UNAUTHENTICATED);
    }

    // A key that is wrong

    /** Also where nobody has to be signed in: whoever sends a key means to come in by it. */
    @ParameterizedTest
    @CsvSource({
        "GET, /api/does-not-exist",
        "GET, /api/api-keys",
        "GET, /api/auth/session",
        "POST, /api/auth/login",
        "POST, /api/auth/logout",
        "DELETE, /api/does-not-exist",
    })
    void keyThatWasNeverCreatedIsRefusedWhateverItAsksFor(String method, String uri) {
        MvcTestResult result = withKey(HttpMethod.valueOf(method), uri, ApiKeySecret.create());

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo(INVALID_KEY);
        assertThat(result.getResponse().getHeaders(HttpHeaders.WWW_AUTHENTICATE))
                .containsExactly("Bearer error=\"invalid_token\"");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Bearer",
                "Bearer ",
                "Bearer pf_short",
                "Bearer not-a-key",
                "Bearer eyJhbGciOiJIUzI1NiJ9.e30.abc",
                "bearer pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3-",
            })
    void whateverIsSentInThePlaceOfAKeyIsRefusedTheSameWay(String authorization) {
        MvcTestResult result =
                mvc.get().uri(NOWHERE).header(HttpHeaders.AUTHORIZATION, authorization).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .isStrictlyEqualTo(INVALID_KEY);
    }

    /** The answer does not say whether a key ever existed. */
    @Test
    void revokedKeyIsRefusedLikeOneThatWasNeverCreated() throws Exception {
        keys.revoke(keyId);

        MvcTestResult revoked = withKey(HttpMethod.GET, NOWHERE, key);
        MvcTestResult unknown = withKey(HttpMethod.GET, NOWHERE, ApiKeySecret.create());

        assertThat(revoked).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(revoked.getResponse().getContentAsString())
                .isEqualTo(unknown.getResponse().getContentAsString());
        assertThat(revoked.getResponse().getHeaderNames())
                .containsExactlyInAnyOrderElementsOf(unknown.getResponse().getHeaderNames());
        assertThat(lastUsedAt()).as("and it is no use of the key").isNull();
    }

    @Test
    void hashOfAKeyIsNoKey() {
        assertThat(withKey(HttpMethod.GET, NOWHERE, ApiKeySecret.hash(key)))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    /** Only the header counts. A URL ends up in logs and histories, so a key has no place in it. */
    @ParameterizedTest
    @ValueSource(strings = {"access_token", "api_key", "key", "token", "Authorization"})
    void keyInTheUrlOrInACookieOrInAnotherHeaderIsNoKey(String name) {
        assertThat(mvc.get().uri(NOWHERE + "?" + name + "=" + key).exchange())
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .isStrictlyEqualTo(UNAUTHENTICATED);
        assertThat(mvc.get().uri(NOWHERE).cookie(new Cookie(name, key)).exchange())
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .isStrictlyEqualTo(UNAUTHENTICATED);
        assertThat(mvc.get().uri(NOWHERE).header("X-" + name, key).exchange())
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .isStrictlyEqualTo(UNAUTHENTICATED);
    }

    // Outside the API

    /** A key is for the API. Of the actuator only the health check is open, to anyone. */
    @ParameterizedTest
    @ValueSource(strings = {"/actuator/env", "/actuator/prometheus", "/actuator"})
    void keyOpensNothingOutsideTheApi(String uri) {
        assertThat(withKey(HttpMethod.GET, uri, key)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(lastUsedAt()).isNull();
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void keyIsNeverLogged(CapturedOutput output) {
        String wrong = ApiKeySecret.create();

        withKey(HttpMethod.GET, NOWHERE, key);
        withKey(HttpMethod.POST, "/api/api-keys", key);
        withKey(HttpMethod.GET, NOWHERE, wrong);
        keys.revoke(keyId);
        withKey(HttpMethod.GET, NOWHERE, key);

        assertThat(output.getAll())
                .doesNotContain(key)
                .doesNotContain(key.substring(11))
                .doesNotContain(wrong)
                .doesNotContain(wrong.substring(11));
    }

    // The real server

    @Test
    void keyLetsARequestInOverTheRealServer() throws Exception {
        URI nowhere = URI.create("http://127.0.0.1:" + port + NOWHERE);

        assertThat(send(nowhere, null).statusCode()).isEqualTo(401);
        assertThat(send(nowhere, "Bearer " + key).statusCode()).isEqualTo(404);
        assertThat(send(nowhere, "bearer " + key).statusCode()).isEqualTo(404);

        HttpResponse<String> refused = send(nowhere, "Bearer " + ApiKeySecret.create());
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(refused.headers().allValues("www-authenticate"))
                .containsExactly("Bearer error=\"invalid_token\"");
        assertThat(refused.body()).contains("\"code\":\"invalid_api_key\"");
    }

    // Every instance

    /** Nothing about a key is kept in memory, so a revocation holds everywhere at once. */
    @Test
    void keyThatIsRevokedAtOneInstanceLetsNobodyInAtAnother() throws Exception {
        try (ConfigurableApplicationContext second =
                new SpringApplicationBuilder(PostflyApplication.class)
                        .properties(SecondPostfly.settings(database))
                        .run()) {
            URI nowhere = baseOf(second).resolve(NOWHERE);
            assertThat(send(nowhere, "Bearer " + key).statusCode()).isEqualTo(404);
            assertThat(send(nowhere, "Bearer " + key).statusCode()).isEqualTo(404);

            keys.revoke(keyId);

            assertThat(send(nowhere, "Bearer " + key).statusCode()).isEqualTo(401);
        }
    }

    // One connection at a time

    /**
     * A request that keeps one connection of the pool and asks for a second one waits for the
     * requests that do the same, and those wait for it, until all give up. Here Postfly has one
     * connection for its requests, so that a single request that does so waits for itself.
     */
    @Test
    void requestWithAKeyAndTheRequestsAboutKeysNeedNoMoreThanOneDatabaseConnectionAtATime()
            throws Exception {
        Map<String, Object> settings = SecondPostfly.settings(database);
        // Two, because the start needs two at once. This test keeps one of them.
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                Connection kept = postfly.getBean(DataSource.class).getConnection()) {
            URI base = baseOf(postfly);

            assertThat(send(base.resolve(NOWHERE), "Bearer " + key).statusCode())
                    .as("the first use, which is noted")
                    .isEqualTo(404);
            assertThat(send(base.resolve(NOWHERE), "Bearer " + key).statusCode()).isEqualTo(404);
            assertThat(send(base.resolve(NOWHERE), "Bearer " + ApiKeySecret.create()).statusCode())
                    .isEqualTo(401);

            HttpResponse<String> created =
                    http.send(
                            asAdmin(base.resolve("/api/api-keys"))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"name\": \"b\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(created.statusCode()).isEqualTo(201);
            assertThat(
                            http.send(
                                            asAdmin(base.resolve("/api/api-keys")).GET().build(),
                                            HttpResponse.BodyHandlers.ofString())
                                    .statusCode())
                    .isEqualTo(200);
            for (int i = 0; i < 2; i++) {
                assertThat(
                                http.send(
                                                asAdmin(base.resolve("/api/api-keys/" + keyId))
                                                        .DELETE()
                                                        .build(),
                                                HttpResponse.BodyHandlers.ofString())
                                        .statusCode())
                        .as("revoking it, and once more")
                        .isEqualTo(204);
            }
            assertThat(send(base.resolve(NOWHERE), "Bearer " + key).statusCode()).isEqualTo(401);
            assertThat(kept.isValid(1)).isTrue();
        }
    }

    // Helpers

    private MvcTestResult withKey(HttpMethod method, String uri, String sent) {
        return mvc.method(method)
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + sent)
                .exchange();
    }

    private Object lastUsedAt() {
        List<Map<String, Object>> rows =
                jdbc.sql("SELECT last_used_at FROM api_keys WHERE id = ?")
                        .param(keyId)
                        .query()
                        .listOfRows();
        return rows.getFirst().get("last_used_at");
    }

    /**
     * A GET over real HTTP.
     *
     * @param authorization the value of the header {@code Authorization}, or {@code null} for none
     */
    private HttpResponse<String> send(URI uri, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A request of the web app with the admin signed in, over real HTTP. */
    private HttpRequest.Builder asAdmin(URI uri) {
        return HttpRequest.newBuilder(uri)
                .header(
                        "Cookie",
                        "postfly_session=%s; XSRF-TOKEN=%s"
                                .formatted(session.getValue(), TestAdmin.CSRF_TOKEN))
                .header("X-XSRF-TOKEN", TestAdmin.CSRF_TOKEN);
    }

    private static URI baseOf(ConfigurableApplicationContext postfly) {
        String itsPort = postfly.getEnvironment().getRequiredProperty("local.server.port");
        return URI.create("http://127.0.0.1:" + itsPort);
    }
}
