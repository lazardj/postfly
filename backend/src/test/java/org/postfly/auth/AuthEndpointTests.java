package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.postfly.ApiAnswers.assertRefused;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.auth.AuthController.EmailAndPassword;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /api/auth/session} and {@code POST /api/auth/setup}. These tests commit their rows and
 * clean up afterwards. {@link SignInTests} has the sign-in and what follows from it.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class AuthEndpointTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e";

    private static final String NOT_AN_ADDRESS = "This is not an email address.";
    private static final String NO_ADDRESS = "Enter an email address.";
    private static final String NO_PASSWORD = "Enter a password.";
    private static final String EMAIL_AND_PASSWORD_ONLY =
            "The request has a field that this URL does not take. It takes: email, password.";

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private PasswordEncoder passwords;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private JsonMapper json;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // The session

    @Test
    void sessionOfANewInstanceSaysThatSetupIsRequired() {
        assertThat(mvc.get().uri("/api/auth/session"))
                .hasStatusOk()
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo("{\"setupRequired\": true, \"user\": null}");
    }

    @Test
    void sessionSaysThatSetupIsOverOnceTheAdminExists() {
        accounts.createFirst(EMAIL, PASSWORD).orElseThrow();

        assertThat(mvc.get().uri("/api/auth/session"))
                .hasStatusOk()
                .bodyJson()
                .isStrictlyEqualTo("{\"setupRequired\": false, \"user\": null}");
    }

    @Test
    void sessionIsNotKeptByABrowserOrAProxy() {
        MvcTestResult result = mvc.get().uri("/api/auth/session").exchange();

        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "DELETE", "PATCH"})
    void sessionTakesGetOnly(String method) {
        assertThat(
                        withToken(mvc.method(org.springframework.http.HttpMethod.valueOf(method)))
                                .uri("/api/auth/session"))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
    }

    // The setup

    @Test
    void setupCreatesTheAdmin(CapturedOutput output) throws Exception {
        MvcTestResult result = setup(" Ana@Example.TEST ", PASSWORD);

        assertThat(result)
                .hasStatus(HttpStatus.CREATED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        User admin = users.findByEmail(EMAIL).orElseThrow();
        assertThat(result).bodyJson().isStrictlyEqualTo(signedIn(admin));
        assertThat(users.count()).isEqualTo(1);
        assertThat(admin.getRole()).isEqualTo("admin");
        assertThat(admin.getPasswordHash()).startsWith("{argon2}");
        assertThat(passwords.matches(PASSWORD, admin.getPasswordHash())).isTrue();

        String body = result.getResponse().getContentAsString();
        String session = result.getResponse().getCookie("postfly_session").getValue();
        assertThat(body).doesNotContain(PASSWORD, admin.getPasswordHash(), "argon2", session);
        assertThat(output.getAll())
                .contains("The admin account was created in the setup of the web UI.")
                .doesNotContain(PASSWORD, EMAIL, "Ana@", admin.getPasswordHash(), session);

        assertThat(mvc.get().uri("/api/auth/session"))
                .bodyJson()
                .isStrictlyEqualTo("{\"setupRequired\": false, \"user\": null}");
    }

    /** Whoever sets the instance up has just typed the password, and need not type it again. */
    @Test
    void setupSignsTheNewAdminIn() {
        MvcTestResult result = setup(EMAIL, PASSWORD);

        assertThat(result).hasStatus(HttpStatus.CREATED);
        User admin = users.findByEmail(EMAIL).orElseThrow();
        Cookie session = result.getResponse().getCookie("postfly_session");
        assertThat(session).isNotNull();
        assertThat(session.isHttpOnly()).isTrue();
        assertThat(session.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(session.getPath()).isEqualTo("/");
        assertThat(session.getMaxAge()).as("30 days").isEqualTo(30 * 24 * 60 * 60);
        assertThat(jdbc.sql("SELECT user_id, token_hash FROM sessions").query().listOfRows())
                .singleElement()
                .isEqualTo(
                        Map.of(
                                "user_id",
                                admin.getId(),
                                "token_hash",
                                SessionToken.hash(session.getValue())));

        Cookie sentBack = new Cookie("postfly_session", session.getValue());
        assertThat(mvc.get().uri("/api/auth/session").cookie(sentBack))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(admin));
        assertThat(mvc.get().uri("/api/nothing-here").cookie(sentBack))
                .as("signed in, and nothing answers at this URL")
                .hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void setupGivesTheBrowserANewCsrfToken() {
        MvcTestResult result = setup(EMAIL, PASSWORD);

        Cookie token = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(token).isNotNull();
        assertThat(token.getValue()).isNotEqualTo(TOKEN).hasSize(36);
        assertThat(token.isHttpOnly()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"email\": \"eve@example.test\", \"password\": \"the password of eve\"}",
                "{\"email\": \"eve@example.test\", \"password\": \"short\"}",
                "not json"
            })
    void setupThatIsRefusedSignsNobodyIn(String body) {
        accounts.createFirst(EMAIL, PASSWORD).orElseThrow();

        MvcTestResult afterTheSetup = setupWith(body);

        assertThat(afterTheSetup.getResponse().getStatus()).isIn(400, 409);
        assertThat(afterTheSetup.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single()).isZero();
    }

    @Test
    void setupWithInputThatCannotBeUsedSignsNobodyIn() {
        MvcTestResult result = setup(EMAIL, "short");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single()).isZero();
    }

    @Test
    void setupIsOverOnceTheAdminExists(CapturedOutput output) {
        accounts.createFirst(EMAIL, PASSWORD).orElseThrow();
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();

        assertThat(setup("eve@example.test", "the password of eve"))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {
                          "code": "setup_done",
                          "message": "The admin account exists already. Sign in instead.",
                          "details": {}
                        }}
                        """);
        assertThat(setup(EMAIL, "the password of eve")).hasStatus(HttpStatus.CONFLICT);

        assertThat(users.findAll()).extracting(User::getEmail).containsExactly(EMAIL);
        assertThat(users.findByEmail(EMAIL).orElseThrow().getPasswordHash()).isEqualTo(hash);
        assertThat(output.getAll()).doesNotContain("was created in the setup");
    }

    /** Whoever asks after the setup learns that it is over, not what is wrong with the input. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"email\": \"not an address\", \"password\": \"short\"}",
                "{}",
                "{\"email\": null, \"password\": null}"
            })
    void setupIsOverWhateverTheRequestHoldsOnceTheAdminExists(String body) {
        accounts.createFirst(EMAIL, PASSWORD).orElseThrow();

        assertThat(setupWith(body))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("setup_done");
    }

    static Stream<Arguments> inputThatCannotBeUsed() {
        String password = "\"password\": \"correct horse battery staple\"";
        String email = "\"email\": \"ana@example.test\"";
        String tooShort = "The password is too short. It needs at least 12 characters.";
        return Stream.of(
                arguments("{\"email\": \"ana\", " + password + "}", "email", NOT_AN_ADDRESS),
                arguments("{\"email\": \"\", " + password + "}", "email", NO_ADDRESS),
                arguments("{\"email\": null, " + password + "}", "email", NO_ADDRESS),
                arguments("{" + password + "}", "email", NO_ADDRESS),
                arguments("{" + email + ", \"password\": \"short\"}", "password", tooShort),
                arguments("{" + email + ", \"password\": \"\"}", "password", NO_PASSWORD),
                arguments("{" + email + ", \"password\": null}", "password", NO_PASSWORD),
                arguments("{" + email + "}", "password", NO_PASSWORD),
                arguments("{}", "email", NO_ADDRESS));
    }

    @ParameterizedTest
    @MethodSource("inputThatCannotBeUsed")
    void setupRefusesInputThatCannotBeUsedAndNamesTheField(
            String body, String field, String message) {
        assertThat(setupWith(body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {
                          "code": "invalid_input",
                          "message": "%s",
                          "details": {"field": "%s"}
                        }}
                        """
                                .formatted(message, field));
        assertThat(users.count()).isZero();
    }

    @Test
    void setupRefusesAPasswordThatIsTooLongWithoutRepeatingIt(CapturedOutput output)
            throws Exception {
        String tooLong = "long-pass-" + "x".repeat(119);

        MvcTestResult result = setup(EMAIL, tooLong);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.details.field")
                .isEqualTo("password");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("long-pass-");
        assertThat(output.getAll()).doesNotContain("long-pass-");
        assertThat(users.count()).isZero();
    }

    /** Jackson alone would read the number as its digits and make them the password. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"email\": \"ana@example.test\", \"password\": 314159265358979}",
                "{\"email\": \"ana@example.test\", \"password\": true}",
                "{\"email\": 5, \"password\": \"correct horse battery staple\"}"
            })
    void setupTakesNoValueOfAnotherKindForAText(String body) {
        MvcTestResult result = setupWith(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(users.count()).isZero();
    }

    /**
     * Jackson alone would skip the field, and the setup would answer as if it had counted: as if
     * the new admin had the role or the id that the request named.
     */
    @ParameterizedTest
    @ValueSource(strings = {"role", "id", "name", "Email", "passwordAgain", "pass_word.2-x"})
    void setupRefusesAFieldThatItDoesNotTakeAndNamesIt(String field) {
        MvcTestResult result =
                setupWith(
                        "{\"email\": \"%s\", \"password\": \"%s\", \"%s\": \"admin\"}"
                                .formatted(EMAIL, PASSWORD, field));

        assertRefused(result, field, EMAIL_AND_PASSWORD_ONLY);
        assertThat(users.count()).isZero();
    }

    /** The answer is the same whatever the field holds, and whatever else the body has. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"role\": \"admin\"}",
                "{\"role\": null, \"email\": \"ana@example.test\"}",
                "{\"role\": {\"is\": [\"owner\", 1]}, \"password\": \"a\", \"id\": 7}",
            })
    void setupRefusesAFieldThatItDoesNotTakeWhateverItHolds(String body) {
        MvcTestResult result = setupWith(body);

        assertRefused(result, "role", EMAIL_AND_PASSWORD_ONLY);
        assertThat(users.count()).isZero();
    }

    /** A password in a field with a misspelled name is still a password. */
    @Test
    void setupDoesNotRepeatTheValueOfAFieldThatItDoesNotTake(CapturedOutput output)
            throws Exception {
        MvcTestResult result =
                setupWith("{\"email\": \"%s\", \"pasword\": \"%s\"}".formatted(EMAIL, PASSWORD));

        assertRefused(result, "pasword", EMAIL_AND_PASSWORD_ONLY);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(PASSWORD);
        assertThat(output.getAll()).doesNotContain(PASSWORD);
        assertThat(users.count()).isZero();
    }

    /** A request can call a field anything, so only a plain name is said back. */
    @ParameterizedTest
    @ValueSource(strings = {"<script>alert(1)</script>", "a b", "pass\\nword", ""})
    void setupDoesNotRepeatTheNameOfAFieldThatIsNotPlain(String field) {
        MvcTestResult result =
                setupWith(
                        "{\"email\": \"%s\", \"password\": \"%s\", \"%s\": 1}"
                                .formatted(EMAIL, PASSWORD, field));

        assertRefused(result, null, EMAIL_AND_PASSWORD_ONLY);
        assertThat(users.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "null",
                "[]",
                "\"some text\"",
                "{\"email\": \"ana@example.test\", \"password\": \"pass-that-is-cut-off",
                "{\"email\": \"ana@example.test\", \"password\": pass-without-quotes}",
                "email=ana@example.test&password=pass-in-a-form"
            })
    void setupRefusesABodyThatIsNotAJsonObjectWithoutRepeatingIt(String body, CapturedOutput output)
            throws Exception {
        MvcTestResult result = setupWith(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .isStrictlyEqualTo(
                        error(
                                "invalid_body",
                                "The request body is missing, or it is not JSON of the form that"
                                        + " this URL takes."));
        assertThat(result.getResponse().getContentAsString()).doesNotContain("pass-");
        assertThat(output.getAll()).doesNotContain("pass-");
        assertThat(users.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"text/plain", "application/x-www-form-urlencoded", "multipart/form-data"})
    void setupTakesJsonOnly(String contentType) {
        MvcTestResult result =
                withToken(mvc.post())
                        .uri("/api/auth/setup")
                        .contentType(contentType)
                        .content(setupBody(EMAIL, PASSWORD))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unsupported_media_type");
        assertThat(users.count()).isZero();
    }

    @Test
    void setupWithoutAContentTypeIsRefused() {
        assertThat(withToken(mvc.post()).uri("/api/auth/setup").content(setupBody(EMAIL, PASSWORD)))
                .hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(users.count()).isZero();
    }

    @Test
    void setupTakesPostOnly() {
        assertThat(mvc.get().uri("/api/auth/setup"))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .hasHeader(HttpHeaders.ALLOW, "POST")
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {
                          "code": "method_not_allowed",
                          "message": "This URL does not take requests with this method.",
                          "details": {}
                        }}
                        """);
        assertThat(
                        withToken(mvc.put())
                                .uri("/api/auth/setup")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(setupBody(EMAIL, PASSWORD)))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(users.count()).isZero();
    }

    @Test
    void onlyOneOfManySetupsAtTheSameMomentCreatesTheAdmin() throws Exception {
        int callers = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();

        try (ExecutorService browsers = Executors.newFixedThreadPool(callers)) {
            List<Future<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                String email = "admin" + i + "@example.test";
                calls.add(
                        browsers.submit(() -> {
                            start.await();
                            return setup(email, PASSWORD).getResponse().getStatus();
                        }));
            }
            start.countDown();
            for (Future<Integer> call : calls) {
                statuses.add(call.get(30, TimeUnit.SECONDS));
            }
        }

        assertThat(statuses).containsOnly(201, 409);
        assertThat(statuses).filteredOn(status -> status == 201).hasSize(1);
        assertThat(users.count()).isEqualTo(1);
    }

    // The CSRF token

    @Test
    void setupWithoutACsrfTokenIsRefused() {
        MvcTestResult result =
                mvc.post()
                        .uri("/api/auth/setup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(setupBody(EMAIL, PASSWORD))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo(
                        error(
                                "csrf_token_invalid",
                                "The request has no valid CSRF token. Send the value of the cookie"
                                        + " XSRF-TOKEN in the header X-XSRF-TOKEN."));
        assertThat(users.count()).isZero();
    }

    /** A page of another site can make the browser send the cookie, but cannot set the header. */
    @Test
    void setupWithTheCookieButWithoutTheHeaderIsRefused() {
        assertThat(
                        mvc.post()
                                .uri("/api/auth/setup")
                                .cookie(new Cookie("XSRF-TOKEN", TOKEN))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(setupBody(EMAIL, PASSWORD)))
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(users.count()).isZero();
    }

    @ParameterizedTest
    @CsvSource({
        "0f8fad5b-d9cb-469f-a165-70867728950e, 7c9e6679-7425-40de-944b-e07fc1f90ae7",
        "0f8fad5b-d9cb-469f-a165-70867728950e, ''",
        "0f8fad5b-d9cb-469f-a165-70867728950e, 0F8FAD5B-D9CB-469F-A165-70867728950E",
        "'', ''",
    })
    void setupWithAHeaderThatIsNotTheCookieIsRefused(String cookie, String header) {
        assertThat(
                        mvc.post()
                                .uri("/api/auth/setup")
                                .cookie(new Cookie("XSRF-TOKEN", cookie))
                                .header("X-XSRF-TOKEN", header)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(setupBody(EMAIL, PASSWORD)))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(users.count()).isZero();
    }

    @Test
    void setupWithTheHeaderButWithoutTheCookieIsRefused() {
        assertThat(
                        mvc.post()
                                .uri("/api/auth/setup")
                                .header("X-XSRF-TOKEN", TOKEN)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(setupBody(EMAIL, PASSWORD)))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(users.count()).isZero();
    }

    @Test
    void apiGivesABrowserWithoutACsrfTokenOneThatScriptsCanRead() {
        MvcTestResult result = mvc.get().uri("/api/auth/session").exchange();

        Cookie token = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(token).isNotNull();
        assertThat(UUID.fromString(token.getValue())).isNotNull();
        assertThat(token.isHttpOnly()).as("the web app has to read it").isFalse();
        assertThat(token.getPath()).isEqualTo("/");
        assertThat(token.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(token.getSecure()).as("the request came over plain HTTP").isFalse();
        assertThat(token.getMaxAge()).as("it lasts as long as the browser is open").isEqualTo(-1);
        assertThat(token.getDomain()).isNull();
    }

    @Test
    void csrfTokenIsDifferentForEveryBrowser() {
        String first =
                mvc.get()
                        .uri("/api/auth/session")
                        .exchange()
                        .getResponse()
                        .getCookie("XSRF-TOKEN")
                        .getValue();
        String second =
                mvc.get()
                        .uri("/api/auth/session")
                        .exchange()
                        .getResponse()
                        .getCookie("XSRF-TOKEN")
                        .getValue();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void csrfCookieIsSecureWhenTheRequestCameOverHttps() {
        MvcTestResult result = mvc.get().uri("/api/auth/session").secure(true).exchange();

        assertThat(result.getResponse().getCookie("XSRF-TOKEN").getSecure()).isTrue();
    }

    @Test
    void apiLeavesTheCsrfTokenOfABrowserAsItIs() {
        MvcTestResult result =
                mvc.get()
                        .uri("/api/auth/session")
                        .cookie(new Cookie("XSRF-TOKEN", TOKEN))
                        .exchange();

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    /** The web app can then send the request again, with the token it was just given. */
    @Test
    void refusalForAMissingCsrfTokenBringsOne() {
        MvcTestResult result =
                mvc.post()
                        .uri("/api/auth/setup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(setupBody(EMAIL, PASSWORD))
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(result.getResponse().getCookie("XSRF-TOKEN")).isNotNull();
    }

    /** Through the real server, the way the web app does it. */
    @Test
    void browserGetsItsTokenFromTheSessionAndSetsUpTheInstanceWithIt() throws Exception {
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        URI base = URI.create("http://127.0.0.1:" + port);

        HttpResponse<String> session =
                http.send(
                        HttpRequest.newBuilder(base.resolve("/api/auth/session")).build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(session.statusCode()).isEqualTo(200);
        assertThat(json.readTree(session.body()).get("setupRequired").asBoolean()).isTrue();
        List<String> cookies = session.headers().allValues("set-cookie");
        assertThat(cookies)
                .singleElement()
                .asString()
                .matches("XSRF-TOKEN=[0-9a-f-]{36}; Path=/; SameSite=Lax");
        String token =
                cookies.getFirst().substring("XSRF-TOKEN=".length(), "XSRF-TOKEN=".length() + 36);

        HttpRequest.Builder setup =
                HttpRequest.newBuilder(base.resolve("/api/auth/setup"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(setupBody(EMAIL, PASSWORD)));

        HttpResponse<String> withoutToken =
                http.send(setup.copy().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(withoutToken.statusCode()).isEqualTo(403);
        assertThat(json.readTree(withoutToken.body()).get("error").get("code").asString())
                .isEqualTo("csrf_token_invalid");
        assertThat(users.count()).isZero();

        HttpResponse<String> created =
                http.send(
                        setup.copy()
                                .header("Cookie", "XSRF-TOKEN=" + token)
                                .header("X-XSRF-TOKEN", token)
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("content-type")).hasValue("application/json");
        JsonNode admin = json.readTree(created.body()).get("user");
        assertThat(admin.get("email").asString()).isEqualTo(EMAIL);
        assertThat(users.findByEmail(EMAIL).orElseThrow().getId())
                .hasToString(admin.get("id").asString());
        assertThat(created.headers().allValues("set-cookie"))
                .as("the session, a new CSRF token, and no session of the servlet container")
                .hasSize(2)
                .anySatisfy(cookie ->
                        assertThat(cookie)
                                .matches(
                                        "postfly_session=[A-Za-z0-9_-]{43}; Path=/;"
                                                + " Max-Age=2592000; Expires=[A-Za-z0-9,: ]+ GMT;"
                                                + " HttpOnly; SameSite=Lax"))
                .anySatisfy(cookie ->
                        assertThat(cookie)
                                .matches("XSRF-TOKEN=[0-9a-f-]{36}; Path=/; SameSite=Lax")
                                .doesNotContain(token));

        HttpResponse<String> again =
                http.send(
                        setup.copy()
                                .header("Cookie", "XSRF-TOKEN=" + token)
                                .header("X-XSRF-TOKEN", token)
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(json.readTree(again.body()).get("error").get("code").asString())
                .isEqualTo("setup_done");
    }

    // What a log could get hold of

    @Test
    void setupRequestDoesNotPrintItsPassword() {
        assertThat(new EmailAndPassword(EMAIL, PASSWORD))
                .hasToString("EmailAndPassword[email=ana@example.test, password=(not shown)]");
        assertThat(new EmailAndPassword(null, null))
                .hasToString("EmailAndPassword[email=null, password=null]");
    }

    private static String signedIn(User user) {
        return "{\"setupRequired\": false, \"user\": {\"id\": \"%s\", \"email\": \"%s\"}}"
                .formatted(user.getId(), user.getEmail());
    }

    /** The body of an error that has nothing to add in its details. */
    private static String error(String code, String message) {
        return "{\"error\": {\"code\": \"%s\", \"message\": \"%s\", \"details\": {}}}"
                .formatted(code, message);
    }

    private MvcTestResult setup(String email, String password) {
        return setupWith(setupBody(email, password));
    }

    private MvcTestResult setupWith(String body) {
        return withToken(mvc.post())
                .uri("/api/auth/setup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private String setupBody(String email, String password) {
        return json.writeValueAsString(new EmailAndPassword(email, password));
    }

    /** The request of a browser that has its token and sends it back, as the web app does. */
    private static MockMvcTester.MockMvcRequestBuilder withToken(
            MockMvcTester.MockMvcRequestBuilder request) {
        return request.cookie(new Cookie("XSRF-TOKEN", TOKEN)).header("X-XSRF-TOKEN", TOKEN);
    }
}
