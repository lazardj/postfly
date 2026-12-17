package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestData;
import org.postfly.auth.AuthController.EmailAndPassword;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The limit on sign-ins that fail, over HTTP. The requests of MockMvc come from {@code 127.0.0.1}
 * unless a test says otherwise. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class SignInLimitTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String WRONG_PASSWORD = "not the password of ana";
    private static final String CSRF_TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e";
    private static final String ELSEWHERE = "203.0.113.9";
    private static final int PER_ADDRESS = 10;
    private static final int PER_EMAIL = 20;

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @Autowired private AdminAccounts accounts;

    @Autowired private JdbcClient jdbc;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void createTheAdmin() {
        data.deleteEverything();
        accounts.createFirst(EMAIL, PASSWORD).orElseThrow();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // From one address

    @Test
    void wrongPasswordsUpToTheLimitGetTheAnswerOfAWrongPassword() {
        for (int i = 0; i < PER_ADDRESS; i++) {
            assertThat(login(EMAIL, WRONG_PASSWORD))
                    .hasStatus(HttpStatus.UNAUTHORIZED)
                    .bodyJson()
                    .extractingPath("$.error.code")
                    .isEqualTo("invalid_credentials");
        }

        assertThat(attempts()).isEqualTo(PER_ADDRESS);
    }

    @Test
    void signInAfterTooManyThatFailedIsRefusedAndToldHowLongToWait() {
        failFromHere(PER_ADDRESS);

        MvcTestResult refused = login(EMAIL, WRONG_PASSWORD);

        assertThat(refused)
                .hasStatus(HttpStatus.TOO_MANY_REQUESTS)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode error = json.readTree(contentOf(refused)).get("error");
        long seconds = error.at("/details/retryAfterSeconds").asLong();
        assertThat(error.propertyNames()).containsExactly("code", "message", "details");
        assertThat(error.get("code").stringValue()).isEqualTo("too_many_sign_in_attempts");
        assertThat(error.get("message").stringValue())
                .isEqualTo("Too many sign-ins have failed. Try again in 15 minutes.");
        assertThat(error.get("details").propertyNames()).containsExactly("retryAfterSeconds");
        assertThat(seconds)
                .as("15 minutes, less the moment that this test took")
                .isBetween(841L, 900L);
        assertThat(refused.getResponse().getHeader("Retry-After"))
                .isEqualTo(String.valueOf(seconds));
    }

    /** Otherwise the limit would only slow down someone who guesses, and not stop them. */
    @Test
    void rightPasswordIsRefusedTooAndSignsNobodyIn() {
        failFromHere(PER_ADDRESS);

        MvcTestResult refused = login(EMAIL, PASSWORD);

        assertThat(refused).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.getResponse().getCookie("postfly_session")).isNull();
        assertThat(jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single()).isZero();
        assertThat(attempts()).as("a sign-in that is refused does not count").isEqualTo(10);
    }

    @Test
    void anotherAddressSignsInAsUsual() {
        failFromHere(PER_ADDRESS);

        assertThat(loginFrom(ELSEWHERE, EMAIL, PASSWORD)).hasStatusOk();
    }

    @Test
    void whoIsSignedInStaysSignedInAndCanSignOut() {
        MvcTestResult signIn = login(EMAIL, PASSWORD);
        Cookie session = signIn.getResponse().getCookie("postfly_session");
        failFromHere(PER_ADDRESS);

        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$.user.email")
                .isEqualTo(EMAIL);
        assertThat(withToken(mvc.post()).uri("/api/auth/logout").cookie(session))
                .hasStatus(HttpStatus.NO_CONTENT);
    }

    // For one email address

    @Test
    void signInForAnEmailAddressIsRefusedAfterTooManyThatFailedFromWherever() {
        for (int i = 0; i < PER_EMAIL; i++) {
            assertThat(loginFrom("198.51.100." + i, EMAIL, WRONG_PASSWORD))
                    .hasStatus(HttpStatus.UNAUTHORIZED);
        }

        MvcTestResult refused = loginFrom(ELSEWHERE, EMAIL, PASSWORD);

        assertThat(refused)
                .hasStatus(HttpStatus.TOO_MANY_REQUESTS)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("too_many_sign_in_attempts");
        assertThat(refused.getResponse().getCookie("postfly_session")).isNull();
    }

    /** Otherwise the answer would tell which email addresses have an account. */
    @ParameterizedTest
    @ValueSource(strings = {EMAIL, "nobody@example.test"})
    void emailAddressIsLimitedTheSameWayWhetherSomeoneHasItOrNot(String email) {
        List<Integer> answers = new ArrayList<>();

        for (int i = 0; i <= PER_EMAIL; i++) {
            answers.add(
                    loginFrom("198.51.100." + i, email, WRONG_PASSWORD).getResponse().getStatus());
        }

        assertThat(answers.subList(0, PER_EMAIL)).containsOnly(401);
        assertThat(answers.getLast()).isEqualTo(429);
    }

    // What does not count

    @Test
    void signInThatSucceedsDoesNotCount() {
        for (int i = 0; i < PER_EMAIL + 5; i++) {
            assertThat(login(EMAIL, PASSWORD)).hasStatusOk();
        }

        assertThat(attempts()).isZero();
    }

    /** These are no guesses: no password is checked for them. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"email\": \"ana@example.test\"}",
                "{\"email\": \"ana@example.test\", \"password\": \"\"}",
                "{\"email\": \"not an address\", \"password\": \"not the password of ana\"}",
                "{\"password\": \"not the password of ana\"}",
                "{\"email\": ",
                ""
            })
    void requestThatIsNoSignInDoesNotCount(String body) {
        for (int i = 0; i < PER_EMAIL + 5; i++) {
            assertThat(loginWith(body)).hasStatus(HttpStatus.BAD_REQUEST);
        }

        assertThat(attempts()).isZero();
        assertThat(login(EMAIL, PASSWORD)).hasStatusOk();
    }

    @Test
    void requestWithoutACsrfTokenDoesNotCount() {
        for (int i = 0; i < PER_EMAIL + 5; i++) {
            assertThat(
                            mvc.post()
                                    .uri("/api/auth/login")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body(EMAIL, WRONG_PASSWORD)))
                    .hasStatus(HttpStatus.FORBIDDEN);
        }

        assertThat(attempts()).isZero();
    }

    /** It cannot be the password of anyone, but it is a guess like any other. */
    @Test
    void passwordThatIsTooLongCounts() {
        assertThat(login(EMAIL, "x".repeat(129))).hasStatus(HttpStatus.UNAUTHORIZED);

        assertThat(attempts()).isEqualTo(1);
    }

    // Over time

    @Test
    void afterFifteenMinutesTheSenderSignsInAgain() {
        failFromHere(PER_ADDRESS);
        assertThat(login(EMAIL, PASSWORD)).hasStatus(HttpStatus.TOO_MANY_REQUESTS);

        attemptsWereMade(Duration.ofMinutes(15).plusSeconds(1));

        assertThat(login(EMAIL, PASSWORD)).hasStatusOk();
        assertThat(attempts()).as("what counts no more is deleted").isZero();
    }

    @Test
    void untilThenTheAnswerSaysHowLongIsLeft() {
        failFromHere(PER_ADDRESS);

        attemptsWereMade(Duration.ofMinutes(14).plusSeconds(20));
        MvcTestResult refused = login(EMAIL, PASSWORD);

        assertThat(refused).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(Long.parseLong(refused.getResponse().getHeader("Retry-After")))
                .isBetween(1L, 40L);
        assertThat(refused)
                .bodyJson()
                .extractingPath("$.error.message")
                .isEqualTo("Too many sign-ins have failed. Try again in 1 minute.");
    }

    // What is kept of a sign-in that failed

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void neitherTheDatabaseNorTheLogKeepsWhatWasTyped(CapturedOutput output) throws Exception {
        String typed = "Eve.Secret@Example.test";
        String password = "the password that eve typed";

        for (int i = 0; i < PER_ADDRESS + 2; i++) {
            login(typed, password);
        }

        byte[] sha256 =
                MessageDigest.getInstance("SHA-256")
                        .digest("eve.secret@example.test".getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> rows =
                jdbc.sql("SELECT address, email_hash FROM sign_in_attempts").query().listOfRows();
        assertThat(rows)
                .hasSize(PER_ADDRESS)
                .containsOnly(
                        Map.of(
                                "address",
                                "127.0.0.1",
                                "email_hash",
                                HexFormat.of().formatHex(sha256)));
        assertThat(output.getOut())
                .containsOnlyOnce("10 sign-ins from 127.0.0.1 have failed within 15 minutes.")
                .doesNotContainIgnoringCase("eve.secret")
                .doesNotContain(password);
    }

    // Behind a reverse proxy

    /** Otherwise everyone behind the proxy would share the ten sign-ins of the proxy. */
    @Test
    void behindAProxyThatIsTrustedTheAddressOfTheClientCounts() throws Exception {
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put("POSTFLY_TRUSTED_PROXIES", "127.0.0.1");

        try (ConfigurableApplicationContext behindAProxy =
                new SpringApplicationBuilder(PostflyApplication.class).properties(settings).run()) {
            URI base = baseOf(behindAProxy);
            for (int i = 0; i < PER_ADDRESS; i++) {
                assertThat(send(base, "198.51.100.7", WRONG_PASSWORD).statusCode()).isEqualTo(401);
            }

            assertThat(send(base, "198.51.100.7", PASSWORD).statusCode()).isEqualTo(429);
            assertThat(send(base, "10.9.9.9, 198.51.100.7", PASSWORD).statusCode())
                    .as("what the client wrote in front of its address changes nothing")
                    .isEqualTo(429);
            assertThat(send(base, "198.51.100.8", PASSWORD).statusCode()).isEqualTo(200);
        }

        assertThat(
                        jdbc.sql("SELECT DISTINCT address FROM sign_in_attempts")
                                .query(String.class)
                                .list())
                .containsExactly("198.51.100.7");
    }

    /** Anyone can send the header. If it counted, a new value would be a new sender. */
    @Test
    void withoutATrustedProxyTheHeaderChangesNothing() throws Exception {
        URI base = URI.create("http://127.0.0.1:" + port);
        for (int i = 0; i < PER_ADDRESS; i++) {
            assertThat(send(base, "198.51.100." + i, WRONG_PASSWORD).statusCode()).isEqualTo(401);
        }

        HttpResponse<String> refused = send(base, "198.51.100.200", PASSWORD);

        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("retry-after")).isPresent();
        assertThat(
                        jdbc.sql("SELECT DISTINCT address FROM sign_in_attempts")
                                .query(String.class)
                                .list())
                .containsExactly("127.0.0.1");
    }

    // Every instance

    /** The count is in the database, so a second instance is no second set of guesses. */
    @Test
    void signInsThatFailedAtOneInstanceCountAtAnother() throws Exception {
        URI base = URI.create("http://127.0.0.1:" + port);
        for (int i = 0; i < PER_ADDRESS; i++) {
            assertThat(send(base, null, WRONG_PASSWORD).statusCode()).isEqualTo(401);
        }

        try (ConfigurableApplicationContext second =
                new SpringApplicationBuilder(PostflyApplication.class)
                        .properties(SecondPostfly.settings(database))
                        .run()) {
            assertThat(send(baseOf(second), null, PASSWORD).statusCode()).isEqualTo(429);
        }
    }

    // At the same moment

    /** Each request that gets the answer of a wrong password had its password checked. */
    @Test
    void wrongPasswordsSentAtTheSameMomentGetNoMoreChecksThanTheLimit() throws Exception {
        URI base = URI.create("http://127.0.0.1:" + port);
        List<CompletableFuture<HttpResponse<String>>> sent = new ArrayList<>();

        for (int i = 0; i < 4 * PER_ADDRESS; i++) {
            sent.add(http.sendAsync(request(base, null, WRONG_PASSWORD), asText()));
        }

        List<Integer> answers = new ArrayList<>();
        for (CompletableFuture<HttpResponse<String>> answer : sent) {
            answers.add(answer.get(60, TimeUnit.SECONDS).statusCode());
        }
        long checked = answers.stream().filter(status -> status == 401).count();
        assertThat(answers).containsOnly(401, 429);
        assertThat(checked).isLessThanOrEqualTo(PER_ADDRESS);
        assertThat(attempts()).isEqualTo(checked);
    }

    /**
     * Sign-ins that arrive at the same moment are all written down before the first of them is
     * refused and taken back. This is the table at such a moment, with 60 from one address. They
     * close that address and not the email address to everyone else.
     */
    @Test
    void manySignInsFromOneAddressAtTheSameMomentDoNotKeepTheAdminOut() {
        for (int i = 0; i < 3 * PER_EMAIL; i++) {
            jdbc.sql(
                            "INSERT INTO sign_in_attempts (address, email_hash, attempted_at)"
                                    + " VALUES (?, ?, ?)")
                    .params(
                            "198.51.100.9",
                            SignInAttempts.hash(EMAIL),
                            Timestamp.from(Instant.now()))
                    .update();
        }

        assertThat(loginFrom("203.0.113.5", EMAIL, PASSWORD)).hasStatusOk();
        assertThat(loginFrom("198.51.100.9", EMAIL, PASSWORD))
                .hasStatus(HttpStatus.TOO_MANY_REQUESTS);
    }

    /**
     * A request that keeps one connection of the pool and asks for a second one waits for the
     * requests that do the same, and those wait for it, until all give up. Here Postfly has one
     * connection for its requests, so that a single request that does so waits for itself. Every
     * way that a sign-in can end is tried: right, wrong, refused for its address and refused for
     * its email address.
     */
    @Test
    void signInNeedsNoMoreThanOneDatabaseConnectionAtATime() throws Exception {
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put("POSTFLY_TRUSTED_PROXIES", "127.0.0.1");
        // Two, because the start needs two at once. This test keeps one of them.
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                Connection kept = postfly.getBean(DataSource.class).getConnection()) {
            URI base = baseOf(postfly);
            for (int i = 0; i < PER_ADDRESS - 1; i++) {
                assertThat(send(base, "198.51.100.7", WRONG_PASSWORD).statusCode()).isEqualTo(401);
            }
            assertThat(send(base, "198.51.100.7", PASSWORD).statusCode()).isEqualTo(200);
            assertThat(send(base, "198.51.100.7", WRONG_PASSWORD).statusCode()).isEqualTo(401);
            assertThat(send(base, "198.51.100.7", PASSWORD).statusCode())
                    .as("refused for its address")
                    .isEqualTo(429);

            for (int i = 0; i < PER_EMAIL - PER_ADDRESS; i++) {
                assertThat(send(base, "203.0.113." + i, WRONG_PASSWORD).statusCode())
                        .isEqualTo(401);
            }
            assertThat(send(base, "203.0.113.200", PASSWORD).statusCode())
                    .as("refused for its email address")
                    .isEqualTo(429);
            assertThat(kept.isValid(1)).isTrue();
        }
        assertThat(attempts()).isEqualTo(PER_EMAIL);
    }

    // Helpers

    private MvcTestResult login(String email, String password) {
        return loginWith(body(email, password));
    }

    private MvcTestResult loginWith(String body) {
        return withToken(mvc.post())
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult loginFrom(String address, String email, String password) {
        return withToken(mvc.post())
                .uri("/api/auth/login")
                .remoteAddress(address)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(email, password))
                .exchange();
    }

    /** Sign-ins from {@code 127.0.0.1} with a wrong password. */
    private void failFromHere(int times) {
        for (int i = 0; i < times; i++) {
            assertThat(login(EMAIL, WRONG_PASSWORD)).hasStatus(HttpStatus.UNAUTHORIZED);
        }
    }

    private String body(String email, String password) {
        return json.writeValueAsString(new EmailAndPassword(email, password));
    }

    private static String contentOf(MvcTestResult result) throws RuntimeException {
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long attempts() {
        return jdbc.sql("SELECT count(*) FROM sign_in_attempts").query(Long.class).single();
    }

    /**
     * Makes every attempt one that was made this long ago, by the clock of this machine, which is
     * the one that Postfly reads. The clock of the database is another one.
     */
    private void attemptsWereMade(Duration ago) {
        jdbc.sql("UPDATE sign_in_attempts SET attempted_at = ?")
                .param(Timestamp.from(Instant.now().minus(ago)))
                .update();
    }

    /** The request of a browser that has its token and sends it back, as the web app does. */
    private static MockMvcTester.MockMvcRequestBuilder withToken(
            MockMvcTester.MockMvcRequestBuilder request) {
        return request.cookie(new Cookie("XSRF-TOKEN", CSRF_TOKEN))
                .header("X-XSRF-TOKEN", CSRF_TOKEN);
    }

    private static URI baseOf(ConfigurableApplicationContext postfly) {
        String itsPort = postfly.getEnvironment().getRequiredProperty("local.server.port");
        return URI.create("http://127.0.0.1:" + itsPort);
    }

    /**
     * A sign-in of ana over real HTTP.
     *
     * @param forwardedFor the value of {@code X-Forwarded-For}, or {@code null} for none
     */
    private HttpResponse<String> send(URI base, String forwardedFor, String password)
            throws Exception {
        return http.send(request(base, forwardedFor, password), asText());
    }

    private HttpRequest request(URI base, String forwardedFor, String password) {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(base.resolve("/api/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("Cookie", "XSRF-TOKEN=" + CSRF_TOKEN)
                        .header("X-XSRF-TOKEN", CSRF_TOKEN)
                        .POST(HttpRequest.BodyPublishers.ofString(body(EMAIL, password)));
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        return request.build();
    }

    private static HttpResponse.BodyHandler<String> asText() {
        return HttpResponse.BodyHandlers.ofString();
    }
}
