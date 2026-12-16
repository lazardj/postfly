package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.idOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.StubDestination.answer;
import static org.postfly.StubDestination.never;
import static org.postfly.StubDestination.status;
import static org.postfly.destinations.DestinationApi.NO_FIELDS;
import static org.postfly.destinations.DestinationApi.NO_SUCH_DESTINATION;

import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.ApiAnswers;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The test request to a destination over HTTP: what the destination gets, and what the answer of
 * the API says came of it. Every request here goes to a stub on this machine, or nowhere. These
 * tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class DestinationTestRequestTests {

    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    /** Written out here, so that a change of what destinations get does not go unnoticed. */
    private static final String TEST_BODY =
            "{\"type\":\"postfly.test\",\"message\":\"A test request from Postfly. It carries no"
                    + " event.\"}";

    private static final String TOKEN = "Bearer tok_1234567890abcdef";
    private static final String SIGNING_SECRET = "sign_correct-horse-battery-staple";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private SecretCipher cipher;

    @Autowired private JsonMapper json;

    @Autowired private DestinationRepository destinations;

    private final StubDestination stub = new StubDestination();
    private Cookie session;
    private DestinationApi api;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new DestinationApi(mvc, session, jdbc);
    }

    @AfterEach
    void cleanUp() {
        stub.close();
        data.deleteEverything();
    }

    // What the destination gets

    @Test
    void testRequestIsAPostWithTheTestBodyThatSaysThatItIsATest() {
        String id = idOf(api.created(body(stub.url("/hooks/billing?team=a"))));

        MvcTestResult result = api.post(id, "test");

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        StubDestination.Request request = stub.request();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.target()).isEqualTo("/hooks/billing?team=a");
        assertThat(new String(request.body(), StandardCharsets.UTF_8)).isEqualTo(TEST_BODY);
        assertThat(json.readTree(request.body()).get("type").asString())
                .as("the body is JSON")
                .isEqualTo("postfly.test");
        assertThat(request.header("Content-Type")).isEqualTo("application/json");
        assertThat(request.header("Postfly-Test")).isEqualTo("true");
        assertThat(request.header("User-Agent")).isEqualTo("Postfly");
        assertThat(request.header("Content-Length")).isEqualTo("85");
        assertThat(request.header("Host")).isEqualTo("127.0.0.1:" + stub.port());
        assertThat(request.header("Connection")).isEqualTo("close");
    }

    /** There is no event and no delivery, so no header may name one. */
    @Test
    void testRequestHasNoneOfTheHeadersThatNameAnEventOrADelivery() {
        String id = idOf(api.created(body(stub.url("/hooks"))));

        api.tested(id);

        assertThat(stub.request().names())
                .containsExactlyInAnyOrder(
                        "Content-Type",
                        "Postfly-Test",
                        "Connection",
                        "Content-Length",
                        "Host",
                        "User-Agent");
    }

    @Test
    void testRequestHasTheHeadersOfTheDestination() {
        String id =
                idOf(
                        api.created(
                                """
                                {"name": "a", "url": "%s", "headers": {"Authorization": "%s",
                                 "X-Env": "production", "User-Agent": "Billing-Client/2"}}
                                """
                                        .formatted(stub.url("/hooks"), TOKEN)));

        api.tested(id);

        StubDestination.Request request = stub.request();
        assertThat(request.header("Authorization")).isEqualTo(TOKEN);
        assertThat(request.header("X-Env")).isEqualTo("production");
        assertThat(request.header("User-Agent"))
                .as("the destination's own one takes the place of Postfly's")
                .isEqualTo("Billing-Client/2");
        assertThat(request.header("Postfly-Test")).isEqualTo("true");
    }

    @Test
    void testRequestIsSignedWithTheSecretOfTheDestinationLikeADelivery() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"signingSecret\": \"%s\"}"
                                        .formatted(stub.url("/hooks"), SIGNING_SECRET)));
        long before = Instant.now().getEpochSecond();

        api.tested(id);

        String[] signature = stub.request().header("Postfly-Signature").split(",");
        assertThat(signature).hasSize(2);
        assertThat(signature[0]).startsWith("t=");
        long time = Long.parseLong(signature[0].substring(2));
        assertThat(time).isBetween(before - 1, Instant.now().getEpochSecond() + 1);
        byte[] signed = (time + "." + TEST_BODY).getBytes(StandardCharsets.UTF_8);
        assertThat(signature[1]).isEqualTo("v1=" + ApiAnswers.hmacSha256(SIGNING_SECRET, signed));
    }

    @Test
    void testRequestToADestinationWithoutASecretIsNotSigned() {
        String id = idOf(api.created(body(stub.url("/hooks"))));

        api.tested(id);

        assertThat(stub.request().header("Postfly-Signature")).isNull();
    }

    @Test
    void pausedDestinationGetsATestRequestToo() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"paused\": true}"
                                        .formatted(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isTrue();
        assertThat(stub.requests()).hasSize(1);
        assertThat(api.row(id)).as("and it stays paused").containsEntry("paused", true);
    }

    @Test
    void everyTestIsOneRequest() {
        String id = idOf(api.created(body(stub.url("/hooks"))));

        api.tested(id);
        api.tested(id);
        api.tested(id);

        assertThat(stub.requests()).hasSize(3);
        assertThat(stub.connections()).isEqualTo(3);
    }

    // What the answer says

    @Test
    void answerSaysThatTheDestinationTookTheRequest() {
        stub.answer(answer(200, "ok", new Header("Content-Type", "text/plain")));
        String id = idOf(api.created(body(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.propertyNames())
                .containsExactly(
                        "succeeded", "statusCode", "durationMs", "responseSnippet", "error");
        assertThat(result.get("succeeded").booleanValue()).isTrue();
        assertThat(result.get("statusCode").intValue()).isEqualTo(200);
        assertThat(result.get("durationMs").intValue()).isBetween(0, 5_000);
        assertThat(result.get("responseSnippet").asString()).isEqualTo("ok");
        assertThat(result.get("error").isNull()).isTrue();
    }

    @Test
    void answerWithoutABodyHasNoSnippet() {
        stub.answer(status(204));
        String id = idOf(api.created(body(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isTrue();
        assertThat(result.get("statusCode").intValue()).isEqualTo(204);
        assertThat(result.get("responseSnippet").isNull()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 202, 204, 299})
    void statusOfThe2xxKindIsSuccess(int status) {
        stub.answer(status(status));
        String id = idOf(api.created(body(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isTrue();
        assertThat(result.get("statusCode").intValue()).isEqualTo(status);
        assertThat(result.get("error").isNull()).isTrue();
    }

    /** What a delivery would not count as delivered is no success here either. */
    @ParameterizedTest
    @ValueSource(ints = {300, 301, 302, 400, 401, 404, 410, 429, 500, 503})
    void everyOtherStatusIsAnAnswerAndNoSuccess(int status) {
        stub.answer(answer(status, "{\"error\": \"no\"}"));
        String id = idOf(api.created(body(stub.url("/hooks"))));

        MvcTestResult answer = api.post(id, "test");

        assertThat(answer).as("the test was made, so the API answers 200").hasStatus(HttpStatus.OK);
        JsonNode result = bodyOf(answer);
        assertThat(result.get("succeeded").booleanValue()).isFalse();
        assertThat(result.get("statusCode").intValue()).isEqualTo(status);
        assertThat(result.get("responseSnippet").asString()).isEqualTo("{\"error\": \"no\"}");
        assertThat(result.get("error").isNull()).isTrue();
        assertThat(stub.requests()).as("it is not tried again").hasSize(1);
    }

    @Test
    void redirectIsAnAnswerAndIsNotFollowed() {
        stub.answer(answer(302, "", new Header("Location", stub.url("/elsewhere"))), status(200));
        String id = idOf(api.created(body(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isFalse();
        assertThat(result.get("statusCode").intValue()).isEqualTo(302);
        assertThat(stub.requests()).hasSize(1);
        assertThat(stub.request().target()).isEqualTo("/hooks");
    }

    @Test
    void onlyTheStartOfALongAnswerIsShown() {
        stub.answer(answer(500, "x".repeat(10_000)));
        String id = idOf(api.created(body(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.get("responseSnippet").asString()).isEqualTo("x".repeat(2048));
    }

    @Test
    void destinationThatDoesNotAnswerInItsTimeIsAnError() {
        stub.answer(never());
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"timeoutMs\": 300}"
                                        .formatted(stub.url("/hooks"))));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isFalse();
        assertThat(result.get("statusCode").isNull()).isTrue();
        assertThat(result.get("responseSnippet").isNull()).isTrue();
        assertThat(result.get("error").asString())
                .isEqualTo("The destination did not answer within 300 ms.");
        assertThat(result.get("durationMs").intValue()).isBetween(300, 5_000);
        assertThat(stub.requests()).as("the request had been sent, once").hasSize(1);
    }

    @Test
    void destinationThatRefusesTheConnectionIsAnError() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }
        String id =
                idOf(api.created(body("http://127.0.0.1:" + closedPort + "/hooks?token=s3cret")));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isFalse();
        assertThat(result.get("statusCode").isNull()).isTrue();
        assertThat(result.get("error").asString())
                .startsWith("The request failed: Connect to http://127.0.0.1:" + closedPort)
                .contains("Connection refused")
                .doesNotContain("s3cret");
        assertThat(result.get("durationMs").intValue()).isBetween(0, 5_000);
    }

    /** The guard stands before a test request as before every attempt. */
    @Test
    void addressThatPostflyNeverSendsToIsAnErrorAndNothingIsSent() {
        String id = idOf(api.created(body("http://169.254.169.254/latest/meta-data/")));

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isFalse();
        assertThat(result.get("statusCode").isNull()).isTrue();
        assertThat(result.get("durationMs").isNull())
                .as("Postfly did not reach out to the destination")
                .isTrue();
        assertThat(result.get("responseSnippet").isNull()).isTrue();
        assertThat(result.get("error").asString())
                .isEqualTo(
                        "169.254.169.254 is a link-local address. Postfly never sends to such"
                                + " addresses.");
    }

    /** A row that was not stored through the API: the test says what is wrong with it. */
    @Test
    void settingsThatCannotBeSentWithAreTheErrorOfTheTest() {
        Destination withoutHttp = data.destination("billing.test/hooks");
        Destination withAHeaderOfPostfly = data.destination(stub.url("/hooks"));
        withAHeaderOfPostfly.setHeaders(cipher.encrypt("{\"Postfly-Test\": \"false\"}"));
        destinations.saveAndFlush(withAHeaderOfPostfly);

        JsonNode url = api.tested(withoutHttp.getId());
        JsonNode header = api.tested(withAHeaderOfPostfly.getId());

        assertThat(url.get("succeeded").booleanValue()).isFalse();
        assertThat(url.get("error").asString())
                .isEqualTo("The destination's URL must start with http:// or https://.");
        assertThat(url.get("durationMs").isNull()).isTrue();
        assertThat(header.get("succeeded").booleanValue()).isFalse();
        assertThat(header.get("error").asString())
                .isEqualTo(
                        "The destination's header Postfly-Test cannot be set. Postfly decides it"
                                + " for every request.");
        assertThat(stub.requests()).isEmpty();
    }

    /** As after a start with another POSTFLY_ENCRYPTION_KEY. */
    @Test
    void headersThatCannotBeDecryptedAreTheErrorOfTheTest() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"headers\": {\"X-A\": \"%s\"}}"
                                        .formatted(stub.url("/hooks"), TOKEN)));
        jdbc.sql(
                        """
                        UPDATE destinations
                        SET headers_enc = set_byte(headers_enc, 20, get_byte(headers_enc, 20) # 1)
                        """)
                .update();

        JsonNode result = api.tested(id);

        assertThat(result.get("succeeded").booleanValue()).isFalse();
        assertThat(result.get("error").asString())
                .startsWith("The destination's headers or its signing secret cannot be used.");
        assertThat(stub.requests()).isEmpty();
    }

    // What a test leaves behind

    @Test
    void nothingOfATestIsStored() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"signingSecret\": \"%s\"}"
                                        .formatted(stub.url("/hooks"), SIGNING_SECRET)));
        Map<String, Object> before = api.row(id);
        stub.answer(status(200), status(500));

        api.tested(id);
        api.tested(id);

        assertThat(api.row(id)).as("not even the time of the last change").isEqualTo(before);
        for (String table : new String[] {"events", "deliveries", "delivery_attempts", "sources"}) {
            assertThat(jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single())
                    .as(table)
                    .isZero();
        }
    }

    @Test
    void testOfOneDestinationSendsNothingToAnother() {
        try (StubDestination other = new StubDestination()) {
            String id = idOf(api.created(body(stub.url("/hooks"))));
            api.created(body(other.url("/hooks")));

            api.tested(id);

            assertThat(stub.requests()).hasSize(1);
            assertThat(other.requests()).isEmpty();
        }
    }

    // What the API does not take

    @Test
    void testOfADestinationThatDoesNotExistIs404AndSendsNothing() {
        api.created(body(stub.url("/hooks")));

        assertNotFound(api.post(UNKNOWN_ID, "test"), NO_SUCH_DESTINATION);

        assertThat(stub.requests()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"url\": \"http://127.0.0.1:1/elsewhere\"}",
                "{\"body\": \"mine\"}",
                "[]",
                "\"now\"",
                "5",
                "true"
            })
    void requestForATestThatSendsSomethingIsRefusedAndNothingIsSent(String body) {
        String id = idOf(api.created(body(stub.url("/hooks"))));

        assertRefused(api.post(id, "test", body), null, NO_FIELDS);

        assertThat(stub.requests()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", " { } "})
    void requestForATestCanSendAnEmptyBody(String body) {
        String id = idOf(api.created(body(stub.url("/hooks"))));

        assertThat(api.post(id, "test", body)).hasStatus(HttpStatus.OK);
        assertThat(stub.requests()).hasSize(1);
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logOfATestHasNeitherTheUrlNorHeadersNorTheAnswer(CapturedOutput output) {
        stub.answer(answer(500, "answer-of-the-destination"));
        String id =
                idOf(
                        api.created(
                                """
                                {"name": "a", "url": "%s", "headers": {"Authorization": "%s"},
                                 "signingSecret": "%s"}
                                """
                                        .formatted(
                                                stub.url("/hooks/token-in-the-url"),
                                                TOKEN,
                                                SIGNING_SECRET)));

        MvcTestResult answer = api.post(id, "test");

        assertThat(textOf(answer)).contains("answer-of-the-destination");
        assertThat(output)
                .contains("A test request was sent to a destination (id %s)".formatted(id))
                .doesNotContain("answer-of-the-destination")
                .doesNotContain("token-in-the-url")
                .doesNotContain("tok_1234567890abcdef")
                .doesNotContain(SIGNING_SECRET)
                .doesNotContain("postfly.test");
    }

    @Test
    void textOfAResultDoesNotShowTheAnswerOfTheDestination() {
        TestResult result = new TestResult(false, 500, 12, "answer-of-the-destination", null);

        assertThat(result.toString())
                .isEqualTo(
                        "TestResult[succeeded=false, statusCode=500, durationMs=12,"
                                + " snippetChars=25, error=null]");
        assertThat(new TestResult(false, null, null, null, "The request failed").toString())
                .isEqualTo(
                        "TestResult[succeeded=false, statusCode=null, durationMs=null,"
                                + " snippetChars=0, error=The request failed]");
    }

    // Helpers

    /** The body that creates a destination with this URL and nothing else. */
    private static String body(String url) {
        return JsonMapper.shared()
                .createObjectNode()
                .put("name", "Billing " + UUID.randomUUID())
                .put("url", url)
                .toString();
    }
}
