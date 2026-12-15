package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.auth.AuthController.EmailAndPassword;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The largest body that the API reads, through the real server: only there does a request come
 * without the length of its body. The sign-in stands for the API, because it is open to anyone.
 */
@IntegrationTest
class ApiBodyLimitTests {

    private static final int MAX = 1024 * 1024;
    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String CSRF_TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e";

    @LocalServerPort private int port;

    @Autowired private AdminAccounts accounts;

    @Autowired private JdbcClient jdbc;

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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void bodyOverTheLimitIsRefused(boolean withItsLength) throws Exception {
        byte[] body = signInOfLength(MAX + 1);

        HttpResponse<String> answer = send(signIn(withItsLength ? sized(body) : inPieces(body)));

        assertThat(answer.statusCode()).isEqualTo(413);
        assertThat(answer.headers().firstValue("content-type")).contains("application/json");
        JsonNode error = json.readTree(answer.body()).get("error");
        assertThat(error.propertyNames()).containsExactly("code", "message", "details");
        assertThat(error.get("code").stringValue()).isEqualTo("body_too_large");
        assertThat(error.get("message").stringValue())
                .isEqualTo("The request body is too large. The API reads up to 1 MiB.");
        assertThat(error.get("details").isEmpty()).isTrue();
        assertThat(sessions()).as("the sign-in in it was not read").isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void bodyOfTheLargestSizeIsRead(boolean withItsLength) throws Exception {
        byte[] body = signInOfLength(MAX);

        HttpResponse<String> answer = send(signIn(withItsLength ? sized(body) : inPieces(body)));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(sessions()).isEqualTo(1);
    }

    /** A body that comes in pieces is read before the API sees it, and handed on whole. */
    @Test
    void smallBodyThatDoesNotSayHowLongItIsIsReadAsUsual() throws Exception {
        byte[] body = json.writeValueAsBytes(new EmailAndPassword(EMAIL, PASSWORD));

        HttpResponse<String> answer = send(signIn(inPieces(body)));

        JsonNode signedIn = json.readTree(answer.body());
        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(signedIn.at("/user/email").stringValue()).isEqualTo(EMAIL);
        assertThat(answer.headers().allValues("set-cookie"))
                .anyMatch(cookie -> cookie.startsWith("postfly_session="));
    }

    @Test
    void wrongSignInThatDoesNotSayHowLongItIsGetsTheUsualAnswer() throws Exception {
        byte[] body =
                json.writeValueAsBytes(new EmailAndPassword(EMAIL, "not the password of ana"));

        HttpResponse<String> answer = send(signIn(inPieces(body)));

        assertThat(answer.statusCode()).isEqualTo(401);
        assertThat(json.readTree(answer.body()).at("/error/code").stringValue())
                .isEqualTo("invalid_credentials");
    }

    /** Nothing reads a body that is too large: not the check of the token, not the sign-in. */
    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/login", "/api/sources", "/api/nothing-here"})
    void bodyOverTheLimitIsRefusedBeforeAnythingElseIsLookedAt(String path) throws Exception {
        HttpRequest withoutTokenOrSession =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(sized(signInOfLength(MAX + 1)))
                        .build();

        HttpResponse<String> answer = send(withoutTokenOrSession);

        assertThat(answer.statusCode()).isEqualTo(413);
        assertThat(answer.headers().allValues("set-cookie")).isEmpty();
    }

    /** Webhooks have a limit of their own, and say so in their own words. */
    @Test
    void webhookIsNotHeldToTheLimitOfTheApi() throws Exception {
        data.source("orders");
        HttpRequest webhook =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/in/orders"))
                        .header("Content-Type", "application/json")
                        .POST(sized(signInOfLength(MAX + 1)))
                        .build();

        HttpResponse<String> answer = send(webhook);

        assertThat(answer.statusCode()).isEqualTo(413);
        assertThat(json.readTree(answer.body()).at("/error/message").stringValue())
                .isEqualTo("The request body is larger than 1048576 bytes.");
    }

    // Helpers

    /** A sign-in of ana with the right password, with spaces after it up to this length. */
    private byte[] signInOfLength(int length) {
        String signIn = json.writeValueAsString(new EmailAndPassword(EMAIL, PASSWORD));
        return (signIn + " ".repeat(length - signIn.length())).getBytes(StandardCharsets.UTF_8);
    }

    private HttpRequest signIn(BodyPublisher body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/login"))
                .header("Content-Type", "application/json")
                .header("Cookie", "XSRF-TOKEN=" + CSRF_TOKEN)
                .header("X-XSRF-TOKEN", CSRF_TOKEN)
                .POST(body)
                .build();
    }

    /** With a {@code Content-Length} header. */
    private static BodyPublisher sized(byte[] body) {
        return BodyPublishers.ofByteArray(body);
    }

    /** Without one: the client then sends the body in chunks. */
    private static BodyPublisher inPieces(byte[] body) {
        return BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body));
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private long sessions() {
        return jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single();
    }
}
