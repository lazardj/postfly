package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.idOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.destinations.DestinationApi.FIELD_NOT_TAKEN;
import static org.postfly.destinations.DestinationApi.NOTHING_AT_THIS_URL;
import static org.postfly.destinations.DestinationApi.NO_FIELDS;
import static org.postfly.destinations.DestinationApi.NO_SUCH_DESTINATION;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.postfly.ApiAnswers;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.AttemptResult;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliverySender;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The destinations of the API over HTTP: creating, reading, deleting, pausing and resuming, and who
 * may. Changes are in {@link DestinationChangeTests}, test requests in {@link
 * DestinationTestRequestTests}. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class DestinationEndpointTests {

    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String BILLING =
            "{\"name\": \"Billing\", \"url\": \"https://billing.test/hooks\"}";

    private static final String TOKEN = "Bearer tok_1234567890abcdef";
    private static final String SIGNING_SECRET = "sign_correct-horse-battery-staple";

    private static final String GIVE_A_NAME = "Give the destination a name.";
    private static final String GIVE_A_URL =
            "Give the destination a URL, such as https://example.com/webhooks.";
    private static final String NOT_HTTP =
            "The destination's URL must start with http:// or https://.";
    private static final String NO_URL = "The destination's URL is not a valid URL.";
    private static final String TIMEOUT =
            "The value of timeoutMs must be a whole number from 100 to 60000.";
    private static final String CONCURRENCY =
            "The value of maxConcurrency must be a whole number from 1 to 1000.";
    private static final String PAUSED = "The value of paused must be true or false.";
    private static final String SECRET_EMPTY =
            "The signing secret cannot be empty. For a destination whose requests are not signed,"
                    + " send null or leave the field out.";
    private static final String SECRET_SPACES =
            "The secret cannot start or end with a space, and it cannot have line breaks or other"
                    + " control characters.";
    private static final String HEADER_NAME =
            "One of the headers has a name that cannot be the name of an HTTP header. A name has"
                    + " up to 100 characters: letters, digits, hyphens and a few other signs,"
                    + " without spaces.";
    private static final String IN_USE =
            "A connection still uses this destination. Delete its connections first.";

    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private SecretCipher cipher;

    @Autowired private JsonMapper json;

    @Autowired private DestinationRepository destinations;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliverySender sender;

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

    // Creating a destination

    @Test
    void createsADestinationWithWhatEveryDestinationStartsWith() {
        Instant before = Instant.now();

        MvcTestResult result = api.create(BILLING);

        assertThat(result)
                .hasStatus(HttpStatus.CREATED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode created = bodyOf(result);
        assertThat(created.propertyNames())
                .containsExactly(
                        "id",
                        "name",
                        "url",
                        "headerNames",
                        "signingSecretSet",
                        "signingSecretHint",
                        "timeoutMs",
                        "maxConcurrency",
                        "paused",
                        "createdAt",
                        "updatedAt");
        assertThat(UUID.fromString(idOf(created)).version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(created.get("name").asString()).isEqualTo("Billing");
        assertThat(created.get("url").asString()).isEqualTo("https://billing.test/hooks");
        assertThat(created.get("headerNames")).isEqualTo(json.readTree("[]"));
        assertThat(created.get("signingSecretSet").booleanValue()).isFalse();
        assertThat(created.get("signingSecretHint").isNull()).isTrue();
        assertThat(created.get("timeoutMs").intValue()).isEqualTo(10_000);
        assertThat(created.get("maxConcurrency").intValue()).isEqualTo(5);
        assertThat(created.get("paused").booleanValue()).isFalse();
        Instant createdAt = Instant.parse(created.get("createdAt").asString());
        assertThat(createdAt).isBetween(before.minusSeconds(5), Instant.now().plusSeconds(5));
        assertThat(Instant.parse(created.get("updatedAt").asString()))
                .as("a new destination was last changed when it was created")
                .isBetween(createdAt, createdAt.plusSeconds(1));

        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(idOf(created)))
                .containsEntry("name", "Billing")
                .containsEntry("url", "https://billing.test/hooks")
                .containsEntry("headers_enc", null)
                .containsEntry("signing_secret_enc", null)
                .containsEntry("timeout_ms", 10_000)
                .containsEntry("max_concurrency", 5)
                .containsEntry("paused", false)
                .containsEntry("created_at", Timestamp.from(createdAt))
                .containsEntry(
                        "updated_at",
                        Timestamp.from(Instant.parse(created.get("updatedAt").asString())));
    }

    @Test
    void createsADestinationWithEveryFieldGiven() {
        JsonNode created =
                api.created(
                        """
                        {"name": "Billing", "url": "http://127.0.0.1:8081/hooks?team=a",
                         "headers": {"Authorization": "%s", "X-Env": "production"},
                         "signingSecret": "%s", "timeoutMs": 2500, "maxConcurrency": 3,
                         "paused": true}
                        """
                                .formatted(TOKEN, SIGNING_SECRET));

        assertThat(created.get("name").asString()).isEqualTo("Billing");
        assertThat(created.get("url").asString()).isEqualTo("http://127.0.0.1:8081/hooks?team=a");
        assertThat(created.get("headerNames"))
                .isEqualTo(json.readTree("[\"Authorization\", \"X-Env\"]"));
        assertThat(created.get("signingSecretSet").booleanValue()).isTrue();
        assertThat(created.get("signingSecretHint").asString()).isEqualTo("aple");
        assertThat(created.get("timeoutMs").intValue()).isEqualTo(2500);
        assertThat(created.get("maxConcurrency").intValue()).isEqualTo(3);
        assertThat(created.get("paused").booleanValue()).isTrue();

        Map<String, Object> row = api.row(idOf(created));
        assertThat(row)
                .containsEntry("url", "http://127.0.0.1:8081/hooks?team=a")
                .containsEntry("timeout_ms", 2500)
                .containsEntry("max_concurrency", 3)
                .containsEntry("paused", true);
        assertThat(decrypted(row, "headers_enc"))
                .isEqualTo("{\"Authorization\":\"%s\",\"X-Env\":\"production\"}".formatted(TOKEN));
        assertThat(decrypted(row, "signing_secret_enc")).isEqualTo(SIGNING_SECRET);
    }

    @Test
    void headersAndSecretOfANewDestinationAreStoredEncrypted() {
        JsonNode created =
                api.created(
                        """
                        {"name": "Billing", "url": "https://billing.test/hooks",
                         "headers": {"Authorization": "%s"}, "signingSecret": "%s"}
                        """
                                .formatted(TOKEN, SIGNING_SECRET));

        String stored =
                jdbc.sql(
                                """
                                SELECT encode(headers_enc, 'escape') || ' '
                                       || encode(signing_secret_enc, 'escape')
                                FROM destinations WHERE id = ?
                                """)
                        .param(UUID.fromString(idOf(created)))
                        .query(String.class)
                        .single();
        assertThat(stored)
                .doesNotContain("tok_1234567890abcdef")
                .doesNotContain("Authorization")
                .doesNotContain(SIGNING_SECRET);
    }

    @Test
    void fieldThatIsSentAsNullGetsWhatADestinationStartsWith() {
        JsonNode created =
                api.created(
                        """
                        {"name": "Billing", "url": "https://billing.test/hooks", "headers": null,
                         "signingSecret": null, "timeoutMs": null, "maxConcurrency": null,
                         "paused": null}
                        """);

        assertThat(created.get("headerNames").isEmpty()).isTrue();
        assertThat(created.get("signingSecretSet").booleanValue()).isFalse();
        assertThat(created.get("timeoutMs").intValue()).isEqualTo(10_000);
        assertThat(created.get("maxConcurrency").intValue()).isEqualTo(5);
        assertThat(created.get("paused").booleanValue()).isFalse();
        assertThat(api.row(idOf(created)))
                .containsEntry("headers_enc", null)
                .containsEntry("signing_secret_enc", null);
    }

    @Test
    void headerOfANewDestinationThatIsSentAsNullIsNoHeader() {
        JsonNode created =
                api.created(
                        """
                        {"name": "Billing", "url": "https://billing.test/hooks",
                         "headers": {"X-A": null}}
                        """);

        assertThat(created.get("headerNames").isEmpty()).isTrue();
        assertThat(api.row(idOf(created))).containsEntry("headers_enc", null);
    }

    @Test
    void answerToCreatingADestinationIsTheAnswerToReadingItAfterwards() {
        JsonNode created =
                api.created(
                        """
                        {"name": "Billing", "url": "https://billing.test/hooks",
                         "headers": {"Authorization": "%s"}, "signingSecret": "%s",
                         "timeoutMs": 2500, "maxConcurrency": 3, "paused": true}
                        """
                                .formatted(TOKEN, SIGNING_SECRET));

        MvcTestResult read = api.get(idOf(created));

        assertThat(read).hasStatus(HttpStatus.OK);
        assertThat(bodyOf(read)).isEqualTo(created);
    }

    @Test
    void nameAndUrlAreStoredWithoutTheSpacesAroundThemAndAnsweredThatWay() {
        JsonNode created =
                api.created(
                        "{\"name\": \"  Billing \\t\", \"url\": \""
                                + " https://billing.test/hooks\\n\"}");

        assertThat(created.get("name").asString()).isEqualTo("Billing");
        assertThat(created.get("url").asString()).isEqualTo("https://billing.test/hooks");
        assertThat(api.row(idOf(created)))
                .containsEntry("name", "Billing")
                .containsEntry("url", "https://billing.test/hooks");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1/hooks",
                "http://127.0.0.1:8080/hooks",
                "https://billing.test",
                "https://billing.test/",
                "https://billing.test:8443/hooks/a/b?token=abc&x=1",
                "HTTPS://Billing.Test/Hooks",
                "http://[::1]:8080/hooks",
                "http://billing_service:3000/hooks",
                "https://bücher.test/hooks",
                "https://billing.test/hooks#part"
            })
    void urlIsStoredAsItWasEntered(String url) {
        JsonNode created =
                api.created(json.createObjectNode().put("name", "a").put("url", url).toString());

        assertThat(created.get("url").asString()).isEqualTo(url);
        assertThat(api.row(idOf(created))).containsEntry("url", url);
    }

    @Test
    void urlCanHaveTwoThousandCharactersAndNotOneMore() {
        String longest = "https://billing.test/" + "a".repeat(2000 - 21);

        assertThat(api.created(body("a", longest)).get("url").asString()).hasSize(2000);
        assertRefused(
                api.create(body("b", longest + "a")),
                "url",
                "The URL can have up to 2000 characters.");
        assertThat(api.rows()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"timeoutMs, 100", "timeoutMs, 60000", "maxConcurrency, 1", "maxConcurrency, 1000"})
    void smallestAndLargestNumbersAreTaken(String field, int number) {
        JsonNode created =
                api.created(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\", \"%s\": %d}"
                                .formatted(field, number));

        assertThat(created.get(field).intValue()).isEqualTo(number);
    }

    @Test
    void nameOfMoreThanAHundredCharactersIsRefused() {
        assertThat(
                        api.created(body("n".repeat(100), "https://billing.test/"))
                                .get("name")
                                .asString())
                .hasSize(100);
        assertRefused(
                api.create(body("n".repeat(101), "https://billing.test/")),
                "name",
                "The name can have up to 100 characters.");
        assertThat(api.rows()).isEqualTo(1);
    }

    static Stream<Arguments> newDestinationsThatCannotBeUsed() {
        String url = "\"url\": \"https://billing.test/hooks\"";
        String rest = "\"name\": \"a\", " + url;
        return Stream.of(
                // The name
                Arguments.of("{" + url + "}", "name", GIVE_A_NAME),
                Arguments.of("{\"name\": null, " + url + "}", "name", GIVE_A_NAME),
                Arguments.of("{\"name\": \"\", " + url + "}", "name", GIVE_A_NAME),
                Arguments.of("{\"name\": \"  \", " + url + "}", "name", GIVE_A_NAME),
                Arguments.of(
                        "{\"name\": 5, " + url + "}", "name", "The value of name must be text."),
                Arguments.of(
                        "{\"name\": \"a\\nb\", " + url + "}",
                        "name",
                        "The name cannot have line breaks or other control characters."),
                // The URL
                Arguments.of("{\"name\": \"a\"}", "url", GIVE_A_URL),
                Arguments.of("{\"name\": \"a\", \"url\": null}", "url", GIVE_A_URL),
                Arguments.of("{\"name\": \"a\", \"url\": \"\"}", "url", GIVE_A_URL),
                Arguments.of("{\"name\": \"a\", \"url\": \"  \"}", "url", GIVE_A_URL),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": 5}", "url", "The value of url must be text."),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": [\"https://billing.test/\"]}",
                        "url",
                        "The value of url must be text."),
                Arguments.of("{\"name\": \"a\", \"url\": \"billing.test/hooks\"}", "url", NOT_HTTP),
                Arguments.of("{\"name\": \"a\", \"url\": \"/hooks\"}", "url", NOT_HTTP),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"ftp://billing.test/\"}", "url", NOT_HTTP),
                Arguments.of("{\"name\": \"a\", \"url\": \"file:///etc/passwd\"}", "url", NOT_HTTP),
                Arguments.of("{\"name\": \"a\", \"url\": \"https://\"}", "url", NO_URL),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/a b\"}", "url", NO_URL),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"https://billing.test:port/\"}",
                        "url",
                        NO_URL),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"https://billing.test:99999/\"}",
                        "url",
                        NO_URL),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\\nX-Evil: 1\"}",
                        "url",
                        NO_URL),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"http:///hooks\"}",
                        "url",
                        "The destination's URL has no host."),
                Arguments.of(
                        "{\"name\": \"a\", \"url\": \"https://user:s3cret@billing.test/hooks\"}",
                        "url",
                        "The destination's URL has a user name or a password in it. Put them in"
                                + " the destination's headers instead."),
                // The time for an attempt
                Arguments.of("{" + rest + ", \"timeoutMs\": 99}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": 60001}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": 0}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": -1}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": 2500.5}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": \"2500\"}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": true}", "timeoutMs", TIMEOUT),
                Arguments.of("{" + rest + ", \"timeoutMs\": [2500]}", "timeoutMs", TIMEOUT),
                // How many at once
                Arguments.of(
                        "{" + rest + ", \"maxConcurrency\": 0}", "maxConcurrency", CONCURRENCY),
                Arguments.of(
                        "{" + rest + ", \"maxConcurrency\": 1001}", "maxConcurrency", CONCURRENCY),
                Arguments.of(
                        "{" + rest + ", \"maxConcurrency\": -5}", "maxConcurrency", CONCURRENCY),
                Arguments.of(
                        "{" + rest + ", \"maxConcurrency\": 1.5}", "maxConcurrency", CONCURRENCY),
                Arguments.of(
                        "{" + rest + ", \"maxConcurrency\": \"5\"}", "maxConcurrency", CONCURRENCY),
                // Paused or not
                Arguments.of("{" + rest + ", \"paused\": \"true\"}", "paused", PAUSED),
                Arguments.of("{" + rest + ", \"paused\": 1}", "paused", PAUSED),
                // The signing secret
                Arguments.of(
                        "{" + rest + ", \"signingSecret\": \"\"}", "signingSecret", SECRET_EMPTY),
                Arguments.of(
                        "{" + rest + ", \"signingSecret\": \" secret-with-a-space\"}",
                        "signingSecret",
                        SECRET_SPACES),
                Arguments.of(
                        "{" + rest + ", \"signingSecret\": \"secret\\nwith a line break\"}",
                        "signingSecret",
                        SECRET_SPACES),
                Arguments.of(
                        "{" + rest + ", \"signingSecret\": \"" + "s".repeat(1001) + "\"}",
                        "signingSecret",
                        "The secret can have up to 1000 characters."),
                Arguments.of(
                        "{" + rest + ", \"signingSecret\": 12345678}",
                        "signingSecret",
                        "The value of signingSecret must be text."),
                Arguments.of(
                        "{" + rest + ", \"signingSecret\": true}",
                        "signingSecret",
                        "The value of signingSecret must be text."),
                // The headers
                Arguments.of(
                        "{" + rest + ", \"headers\": \"X-A: 1\"}",
                        "headers",
                        "The value of headers must be a JSON object."),
                Arguments.of(
                        "{" + rest + ", \"headers\": [{\"X-A\": \"1\"}]}",
                        "headers",
                        "The value of headers must be a JSON object."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X A\": \"1\"}}", "headers", HEADER_NAME),
                Arguments.of("{" + rest + ", \"headers\": {\"\": \"1\"}}", "headers", HEADER_NAME),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X-A\": 1}}",
                        "headers",
                        "The value of the header X-A must be text, or null to take the header"
                                + " away."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X-A\": \"\"}}",
                        "headers",
                        "The header X-A has no value. To take a header away, send null for it."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X-A\": \"1\", \"x-a\": \"2\"}}",
                        "headers",
                        "The request names the header x-a more than once."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X-A\": \"" + "v".repeat(4001) + "\"}}",
                        "headers",
                        "The value of the header X-A can have up to 4000 characters."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X-A\": \"one\\ntwo\"}}",
                        "headers",
                        "The destination's header X-A has a line break or another control"
                                + " character in its value."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"Host\": \"elsewhere.test\"}}",
                        "headers",
                        "The destination's header Host cannot be set. Postfly decides it for every"
                                + " request."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"content-length\": \"5\"}}",
                        "headers",
                        "The destination's header content-length cannot be set. Postfly decides it"
                                + " for every request."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"Postfly-Signature\": \"t=1,v1=00\"}}",
                        "headers",
                        "The destination's header Postfly-Signature cannot be set. Postfly decides"
                                + " it for every request."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"Postfly-Test\": \"true\"}}",
                        "headers",
                        "The destination's header Postfly-Test cannot be set. Postfly decides it"
                                + " for every request."),
                Arguments.of(
                        "{" + rest + ", \"headers\": {\"X-A\": \"1\", \"Connection\": \"keep\"}}",
                        "headers",
                        "The destination's header Connection cannot be set. Postfly decides it for"
                                + " every request."),
                // Fields that the URL does not take
                Arguments.of("{" + rest + ", \"enabled\": true}", "enabled", FIELD_NOT_TAKEN),
                Arguments.of("{" + rest + ", \"timeout\": 5000}", "timeout", FIELD_NOT_TAKEN),
                Arguments.of("{" + rest + ", \"Url\": \"x\"}", "Url", FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + rest + ", \"id\": \"" + UNKNOWN_ID + "\"}", "id", FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + rest + ", \"headerNames\": [\"X-A\"]}",
                        "headerNames",
                        FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + rest + ", \"signingSecretSet\": true}",
                        "signingSecretSet",
                        FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + rest + ", \"createdAt\": \"2026-01-01T00:00:00Z\"}",
                        "createdAt",
                        FIELD_NOT_TAKEN));
    }

    @ParameterizedTest
    @MethodSource("newDestinationsThatCannotBeUsed")
    void newDestinationThatCannotBeUsedIsRefusedAsInputOfItsFieldAndNothingIsStored(
            String body, String field, String message) {
        assertRefused(api.create(body), field, message);
        assertThat(api.rows()).isZero();
    }

    @Test
    void destinationWithMoreThanFiftyHeadersIsRefused() {
        StringBuilder headers = new StringBuilder();
        for (int i = 1; i <= 51; i++) {
            headers.append(i == 1 ? "" : ", ").append("\"X-%d\": \"v\"".formatted(i));
        }

        assertRefused(
                api.create(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\", \"headers\": {%s}}"
                                .formatted(headers)),
                "headers",
                "A destination can have up to 50 headers.");
        assertThat(api.rows()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"text\"", "5", "null", "[{\"name\": \"a\"}]"})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        MvcTestResult result = api.create(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(api.rows()).isZero();
    }

    @Test
    void refusalOfASecretOrAHeaderDoesNotRepeatItsValue() {
        MvcTestResult secret =
                api.create(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\","
                                + " \"signingSecret\": \" do-not-repeat-this-secret\"}");
        MvcTestResult header =
                api.create(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\", \"headers\":"
                                + " {\"Authorization\": \"Bearer do-not-repeat\\nthis-token\"}}");
        MvcTestResult url =
                api.create(
                        "{\"name\": \"a\", \"url\":"
                                + " \"https://user:do-not-repeat-this-password@billing.test/\"}");

        for (MvcTestResult result : List.of(secret, header, url)) {
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(textOf(result)).doesNotContain("do-not-repeat");
        }
    }

    // What a destination that the API created gets

    @Test
    void deliveryToADestinationOfTheApiHasItsHeadersAndIsSignedWithItsSecret() {
        String id =
                idOf(
                        api.created(
                                """
                                {"name": "Billing", "url": "%s",
                                 "headers": {"Authorization": "%s", "X-Env": "production"},
                                 "signingSecret": "%s"}
                                """
                                        .formatted(
                                                stub.url("/hooks?team=a"), TOKEN, SIGNING_SECRET)));

        AttemptResult result = send(id);

        assertThat(result).isInstanceOf(AttemptResult.Response.class);
        StubDestination.Request request = stub.request();
        assertThat(request.target()).isEqualTo("/hooks?team=a");
        assertThat(request.header("Authorization")).isEqualTo(TOKEN);
        assertThat(request.header("X-Env")).isEqualTo("production");
        assertThat(request.body()).isEqualTo(BODY);
        String[] signature = request.header("Postfly-Signature").split(",");
        assertThat(signature[0]).startsWith("t=");
        byte[] signed =
                (signature[0].substring(2) + "." + new String(BODY, StandardCharsets.UTF_8))
                        .getBytes(StandardCharsets.UTF_8);
        assertThat(signature[1]).isEqualTo("v1=" + ApiAnswers.hmacSha256(SIGNING_SECRET, signed));
    }

    @Test
    void deliveryToADestinationOfTheApiWithNothingButAUrlHasNeitherHeadersNorASignature() {
        String id = idOf(api.created(body("Billing", stub.url("/hooks"))));

        send(id);

        assertThat(stub.request().names())
                .doesNotContain("Authorization", "Postfly-Signature", "Postfly-Test");
    }

    @Test
    void deliveryGoesByTheTimeoutThatTheDestinationWasCreatedWith() {
        stub.answer(StubDestination.never());
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"timeoutMs\": 150}"
                                        .formatted(stub.url("/hooks"))));

        AttemptResult result = send(id);

        assertThat(result).isInstanceOf(AttemptResult.Failure.class);
        assertThat(((AttemptResult.Failure) result).error())
                .isEqualTo("The destination did not answer within 150 ms.");
    }

    @Test
    void destinationThatIsCreatedPausedGetsNoDeliveriesUntilItIsResumed() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"%s\", \"paused\": true}"
                                        .formatted(stub.url("/hooks"))));
        delivery(id);

        assertThat(claimable()).as("while it is paused").isEmpty();

        assertThat(api.post(id, "resume")).hasStatus(HttpStatus.OK);
        assertThat(claimable()).as("after it was resumed").hasSize(1);
    }

    // Reading

    @Test
    void listIsEmptyWhileThereIsNoDestination() {
        MvcTestResult result = api.list();

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(result)).isEqualTo(json.readTree("{\"items\": []}"));
    }

    /** A list that looks narrowed would be taken for one that was. */
    @ParameterizedTest
    @CsvSource({
        "?paused=true, paused",
        "?name=Billing, name",
        "?limit=1&cursor=x, cursor",
        "?x, x"
    })
    void listTakesNoParametersAndRefusesOne(String query, String named) {
        api.created(BILLING);

        MvcTestResult result =
                TestAdmin.signedIn(mvc.get().uri("/api/destinations" + query), session).exchange();

        assertRefused(result, named, "This URL takes no parameters.");
    }

    @Test
    void listHasEveryDestinationTheOldestFirstAsReadingItAnswers() {
        JsonNode first = api.created(body("first", "https://first.test/"));
        JsonNode second =
                api.created(
                        """
                        {"name": "second", "url": "https://second.test/",
                         "headers": {"Authorization": "%s"}, "signingSecret": "%s",
                         "paused": true}
                        """
                                .formatted(TOKEN, SIGNING_SECRET));
        JsonNode third = api.created(body("third", "https://third.test/"));

        JsonNode list = bodyOf(api.list());

        assertThat(list.propertyNames()).containsExactly("items");
        assertThat(list.get("items").valueStream().toList())
                .containsExactly(first, second, third)
                .containsExactly(
                        bodyOf(api.get(idOf(first))),
                        bodyOf(api.get(idOf(second))),
                        bodyOf(api.get(idOf(third))));
    }

    @Test
    void readingADestinationThatDoesNotExistIs404() {
        api.created(BILLING);

        assertNotFound(api.get(UNKNOWN_ID), NO_SUCH_DESTINATION);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"1", "billing", "0193a6b2-7c1e-7000-8000", "0193a6b2-7c1e-7000-8000-xyz"})
    void urlWithSomethingThatIsNoIdIs404(String id) {
        assertNotFound(api.get(id), NOTHING_AT_THIS_URL);
        assertNotFound(api.change(id, "{}"), NOTHING_AT_THIS_URL);
        assertNotFound(api.delete(id), NOTHING_AT_THIS_URL);
        assertNotFound(api.post(id, "pause"), NOTHING_AT_THIS_URL);
        assertNotFound(api.post(id, "resume"), NOTHING_AT_THIS_URL);
        assertNotFound(api.post(id, "test"), NOTHING_AT_THIS_URL);
    }

    @Test
    void answersAboutDestinationsAreNotKeptByABrowserOrAProxy() {
        String id = idOf(api.created(body("a", stub.url("/hooks"))));

        for (MvcTestResult result :
                List.of(
                        api.list(),
                        api.get(id),
                        api.post(id, "pause"),
                        api.post(id, "resume"),
                        api.post(id, "test"))) {
            assertThat(result).hasStatus(HttpStatus.OK);
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                    .contains("no-store");
        }
    }

    // The secret and the headers in answers

    @Test
    void noAnswerHasTheSecretOrTheValueOfAHeaderButEveryOneNamesTheHeadersAndShowsTheSecretsEnd() {
        List<MvcTestResult> answers = new ArrayList<>();
        answers.add(
                api.create(
                        """
                        {"name": "Billing", "url": "%s",
                         "headers": {"Authorization": "%s", "X-Env": "production-value"},
                         "signingSecret": "%s"}
                        """
                                .formatted(stub.url("/hooks"), TOKEN, SIGNING_SECRET)));
        String id = idOf(bodyOf(answers.getFirst()));
        answers.add(api.get(id));
        answers.add(api.change(id, "{\"name\": \"Renamed\"}"));
        answers.add(api.post(id, "pause"));
        answers.add(api.post(id, "resume"));
        answers.add(api.list());

        for (MvcTestResult answer : answers) {
            assertThat(textOf(answer))
                    .doesNotContain(SIGNING_SECRET)
                    .doesNotContain("tok_1234567890abcdef")
                    .doesNotContain("production-value")
                    .contains("\"headerNames\":[\"Authorization\",\"X-Env\"]")
                    .contains("\"signingSecretSet\":true")
                    .contains("\"signingSecretHint\":\"aple\"");
        }
        assertThat(textOf(api.post(id, "test")))
                .doesNotContain(SIGNING_SECRET)
                .doesNotContain("tok_1234567890abcdef")
                .doesNotContain("production-value");
    }

    @Test
    void secretOfFewerThanSixteenCharactersShowsNothingOfItself() {
        JsonNode created =
                api.created(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\","
                                + " \"signingSecret\": \"0123456789abcde\"}");

        assertThat(created.get("signingSecretSet").booleanValue()).isTrue();
        assertThat(created.get("signingSecretHint").isNull()).isTrue();
        assertThat(textOf(api.get(idOf(created)))).doesNotContain("bcde");
    }

    @Test
    void secretOfSixteenCharactersShowsItsLastFour() {
        JsonNode created =
                api.created(
                        "{\"name\": \"a\", \"url\": \"https://billing.test/\","
                                + " \"signingSecret\": \"0123456789abcdef\"}");

        assertThat(created.get("signingSecretHint").asString()).isEqualTo("cdef");
    }

    /** As after a start with another POSTFLY_ENCRYPTION_KEY: the destination can still be seen. */
    @Test
    void destinationWithHeadersAndASecretThatCannotBeDecryptedIsStillAnswered() {
        String id =
                idOf(
                        api.created(
                                """
                                {"name": "Billing", "url": "https://billing.test/hooks",
                                 "headers": {"Authorization": "%s"}, "signingSecret": "%s"}
                                """
                                        .formatted(TOKEN, SIGNING_SECRET)));
        jdbc.sql(
                        """
                        UPDATE destinations
                        SET headers_enc = set_byte(headers_enc, 20, get_byte(headers_enc, 20) # 1),
                            signing_secret_enc = set_byte(
                                signing_secret_enc, 20, get_byte(signing_secret_enc, 20) # 1)
                        """)
                .update();

        for (JsonNode answer :
                List.of(bodyOf(api.get(id)), bodyOf(api.list()).get("items").get(0))) {
            assertThat(answer.get("name").asString()).isEqualTo("Billing");
            assertThat(answer.get("headerNames").isNull())
                    .as("null, and not the empty list of a destination without headers")
                    .isTrue();
            assertThat(answer.get("signingSecretSet").booleanValue()).isTrue();
            assertThat(answer.get("signingSecretHint").isNull()).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "[]", "{\"X-A\": 5}", "\"X-A: 1\""})
    void destinationWithStoredHeadersThatAreNotWhatPostflyStoresIsStillAnswered(String stored) {
        Destination destination = data.destination();
        destination.setHeaders(cipher.encrypt(stored));
        destinations.saveAndFlush(destination);

        JsonNode answer = bodyOf(api.get(destination.getId()));

        assertThat(answer.get("headerNames").isNull()).isTrue();
        assertThat(answer.get("url").asString()).isEqualTo("https://billing.test/hooks");
    }

    // Deleting

    @Test
    void deletingADestinationRemovesItAndLeavesTheOthers() {
        String id = idOf(api.created(BILLING));
        String other = idOf(api.created(body("other", "https://other.test/")));

        MvcTestResult result = api.delete(id);

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(textOf(result)).isEmpty();
        assertThat(api.rows()).isEqualTo(1);
        assertNotFound(api.get(id), NO_SUCH_DESTINATION);
        assertThat(api.get(other)).hasStatus(HttpStatus.OK);
    }

    @Test
    void destinationThatAConnectionUsesCannotBeDeleted() {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);
        Connection connection =
                data.connection(data.source("shop"), destinations.findById(uuid(id)).orElseThrow());

        assertError(api.delete(id), HttpStatus.CONFLICT, "destination_in_use", IN_USE);

        assertThat(api.row(id)).isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM connections").query(Long.class).single())
                .isEqualTo(1);

        jdbc.sql("DELETE FROM connections WHERE id = ?").param(connection.getId()).update();
        assertThat(api.delete(id))
                .as("once the connection is gone")
                .hasStatus(HttpStatus.NO_CONTENT);
        assertThat(api.rows()).isZero();
    }

    /** Also a connection that is switched off holds on to its destination. */
    @Test
    void destinationThatADisabledConnectionUsesCannotBeDeletedEither() {
        String id = idOf(api.created(BILLING));
        data.connection(
                data.source("shop"), destinations.findById(uuid(id)).orElseThrow(), null, false);

        assertError(api.delete(id), HttpStatus.CONFLICT, "destination_in_use", IN_USE);
        assertThat(api.rows()).isEqualTo(1);
    }

    @Test
    void deletingADestinationThatDoesNotExistIs404AndDeletesNothing() {
        String id = idOf(api.created(BILLING));

        assertNotFound(api.delete(UNKNOWN_ID), NO_SUCH_DESTINATION);
        assertThat(api.rows()).isEqualTo(1);

        assertThat(api.delete(id)).hasStatus(HttpStatus.NO_CONTENT);
        assertNotFound(api.delete(id), NO_SUCH_DESTINATION);
    }

    // Pausing and resuming

    @Test
    void pausingADestinationHoldsItBackAndChangesNothingElse() {
        JsonNode created =
                api.created(
                        """
                        {"name": "Billing", "url": "https://billing.test/hooks",
                         "headers": {"Authorization": "%s"}, "signingSecret": "%s",
                         "timeoutMs": 2500, "maxConcurrency": 3}
                        """
                                .formatted(TOKEN, SIGNING_SECRET));
        String id = idOf(created);
        Map<String, Object> before = api.row(id);

        MvcTestResult result = api.post(id, "pause");

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode paused = bodyOf(result);
        assertThat(paused.get("paused").booleanValue()).isTrue();
        assertThat(paused).isEqualTo(bodyOf(api.get(id)));
        assertThat(withoutPausedAndUpdated(paused)).isEqualTo(withoutPausedAndUpdated(created));
        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry("paused", true);
        assertThat(without(after, "paused", "updated_at"))
                .isEqualTo(without(before, "paused", "updated_at"));
        assertThat((Timestamp) after.get("updated_at"))
                .isAfter((Timestamp) before.get("updated_at"));
    }

    @Test
    void resumingADestinationLetsItGoAgainAndChangesNothingElse() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"https://billing.test/\","
                                        + " \"paused\": true}"));
        Map<String, Object> before = api.row(id);

        JsonNode resumed = bodyOf(api.post(id, "resume"));

        assertThat(resumed.get("paused").booleanValue()).isFalse();
        assertThat(resumed).isEqualTo(bodyOf(api.get(id)));
        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry("paused", false);
        assertThat(without(after, "paused", "updated_at"))
                .isEqualTo(without(before, "paused", "updated_at"));
    }

    @ParameterizedTest
    @CsvSource({"pause, true", "resume, false"})
    void pausingWhatIsPausedAndResumingWhatIsNotChangesNothing(String what, boolean paused) {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"url\": \"https://billing.test/\","
                                        + " \"paused\": %s}".formatted(paused)));
        Map<String, Object> before = api.row(id);

        MvcTestResult result = api.post(id, what);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(bodyOf(result).get("paused").booleanValue()).isEqualTo(paused);
        assertThat(api.row(id)).as("not even the time of the last change").isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({"pause", "resume"})
    void pausingAndResumingLeaveTheOtherDestinationsAlone(String what) {
        String id = idOf(api.created(body("a", "https://a.test/")));
        String paused =
                idOf(
                        api.created(
                                "{\"name\": \"b\", \"url\": \"https://b.test/\", \"paused\":"
                                        + " true}"));
        String running = idOf(api.created(body("c", "https://c.test/")));
        Map<String, Object> pausedBefore = api.row(paused);
        Map<String, Object> runningBefore = api.row(running);

        assertThat(api.post(id, what)).hasStatus(HttpStatus.OK);

        assertThat(api.row(paused)).isEqualTo(pausedBefore);
        assertThat(api.row(running)).isEqualTo(runningBefore);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "pause | {\"paused\": false}",
                "pause | {\"name\": \"b\"}",
                "pause | []",
                "pause | \"now\"",
                "pause | 5",
                "resume | {\"paused\": true}",
                "resume | [1]",
                "resume | true"
            })
    void requestToPauseOrResumeThatSendsSomethingIsRefusedAndNothingChanges(
            String what, String body) {
        String id = idOf(api.created(body("a", "https://billing.test/")));
        if (what.equals("resume")) {
            api.post(id, "pause");
        }
        Map<String, Object> before = api.row(id);

        assertRefused(api.post(id, what, body), null, NO_FIELDS);

        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "  {  }  "})
    void requestToPauseCanSendAnEmptyBody(String body) {
        String id = idOf(api.created(body("a", "https://billing.test/")));

        assertThat(api.post(id, "pause", body)).hasStatus(HttpStatus.OK);
        assertThat(api.row(id)).containsEntry("paused", true);
    }

    @Test
    void pausingOrResumingADestinationThatDoesNotExistIs404() {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        assertNotFound(api.post(UNKNOWN_ID, "pause"), NO_SUCH_DESTINATION);
        assertNotFound(api.post(UNKNOWN_ID, "resume"), NO_SUCH_DESTINATION);

        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void pausedDestinationGetsNoDeliveriesAndAResumedOneGetsThoseThatWaited() {
        String id = idOf(api.created(body("a", stub.url("/hooks"))));
        delivery(id);
        delivery(id);

        api.post(id, "pause");
        assertThat(claimable()).as("while it is paused").isEmpty();

        api.post(id, "resume");
        assertThat(claimable()).as("after it was resumed").hasSize(2);
    }

    // Who may

    static Stream<Arguments> requests() {
        return Stream.of(
                Arguments.of("GET", "/api/destinations", null, 200),
                Arguments.of(
                        "POST",
                        "/api/destinations",
                        "{\"name\": \"b\", \"url\": \"https://b.test/\"}",
                        201),
                Arguments.of("GET", "/api/destinations/{id}", null, 200),
                Arguments.of("PATCH", "/api/destinations/{id}", "{\"name\": \"b\"}", 200),
                Arguments.of("POST", "/api/destinations/{id}/pause", null, 200),
                Arguments.of("POST", "/api/destinations/{id}/resume", null, 200),
                Arguments.of("POST", "/api/destinations/{id}/test", null, 200),
                Arguments.of("DELETE", "/api/destinations/{id}", null, 204));
    }

    @ParameterizedTest
    @MethodSource("requests")
    void apiKeyCanDoEverythingWithDestinationsAndNeedsNoCsrfToken(
            String method, String uri, String body, int status) {
        String key = TestAdmin.createKey(mvc, session);
        String id = idOf(api.created(body("a", stub.url("/hooks"))));

        MvcTestResult result =
                request(method, uri.replace("{id}", id), body)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result.getResponse().getStatus()).isEqualTo(status);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void nobodyGetsToTheDestinationsWithoutSigningInOrAKey(
            String method, String uri, String body, int status) {
        String id = idOf(api.created(body("a", stub.url("/hooks/do-not-show"))));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                TestAdmin.withCsrfToken(request(method, uri.replace("{id}", id), body)).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result)).doesNotContain(id).doesNotContain("do-not-show");
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    @ParameterizedTest
    @MethodSource("requests")
    void keyThatWasRevokedGetsNowhere(String method, String uri, String body, int status) {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        String id = idOf(api.created(body("a", stub.url("/hooks"))));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                request(method, uri.replace("{id}", id), body)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    @ParameterizedTest
    @MethodSource("requests")
    void changeBySomeoneSignedInNeedsTheCsrfToken(
            String method, String uri, String body, int status) {
        String id = idOf(api.created(body("a", stub.url("/hooks"))));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                request(method, uri.replace("{id}", id), body).cookie(session).exchange();

        if (method.equals("GET")) {
            assertThat(result).hasStatus(HttpStatus.OK);
        } else {
            assertThat(result)
                    .hasStatus(HttpStatus.FORBIDDEN)
                    .bodyJson()
                    .extractingPath("$.error.code")
                    .isEqualTo("csrf_token_invalid");
        }
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "PUT, /api/destinations",
        "DELETE, /api/destinations",
        "PATCH, /api/destinations",
        "PUT, /api/destinations/{id}",
        "POST, /api/destinations/{id}",
        "GET, /api/destinations/{id}/pause",
        "PATCH, /api/destinations/{id}/pause",
        "GET, /api/destinations/{id}/resume",
        "DELETE, /api/destinations/{id}/resume",
        "GET, /api/destinations/{id}/test",
        "PUT, /api/destinations/{id}/test",
    })
    void urlOfTheDestinationsDoesNotTakeEveryMethod(String method, String uri) {
        String id = idOf(api.created(body("a", stub.url("/hooks"))));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                TestAdmin.signedIn(request(method, uri.replace("{id}", id), "{}"), session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.row(id)).isEqualTo(before);
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/destinations/{id}/",
                "/api/destinations/{id}/unpause",
                "/api/destinations/{id}/headers",
                "/api/destinations/{id}/test/again"
            })
    void urlBelowADestinationThatTheApiDoesNotHaveIs404(String uri) {
        String id = idOf(api.created(BILLING));

        assertNotFound(
                mvc.get().uri(uri.replace("{id}", id)).cookie(session).exchange(),
                NOTHING_AT_THIS_URL);
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logNamesADestinationByItsIdAndShowsNeitherItsUrlNorItsSecrets(CapturedOutput output) {
        String replacement = "replacement-secret-9876543210";
        JsonNode created =
                api.created(
                        """
                        {"name": "Name of the billing", "url": "%s",
                         "headers": {"Authorization": "%s"}, "signingSecret": "%s"}
                        """
                                .formatted(
                                        stub.url("/hooks/token-in-the-url"),
                                        TOKEN,
                                        SIGNING_SECRET));
        String id = idOf(created);
        api.changed(
                id,
                "{\"signingSecret\": \"%s\", \"headers\": {\"X-Api-Key\": \"key-9876543210\"}}"
                        .formatted(replacement));
        api.changed(id, "{}");
        api.post(id, "pause");
        api.post(id, "pause");
        api.post(id, "resume");
        api.post(id, "resume");
        api.tested(id);
        assertRefused(
                api.change(id, "{\"signingSecret\": \" %s\"}".formatted(SIGNING_SECRET)),
                "signingSecret",
                SECRET_SPACES);
        assertThat(api.delete(id)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(output)
                .contains("A destination was created (id %s)".formatted(id))
                .contains("A destination was changed (id %s): headers, signingSecret".formatted(id))
                .contains("A destination was paused (id %s)".formatted(id))
                .contains("A destination was resumed (id %s)".formatted(id))
                .contains("A test request was sent to a destination (id %s)".formatted(id))
                .contains("A destination was deleted (id %s)".formatted(id))
                .doesNotContain(SIGNING_SECRET)
                .doesNotContain(replacement)
                .doesNotContain("tok_1234567890abcdef")
                .doesNotContain("key-9876543210")
                .doesNotContain("token-in-the-url")
                .doesNotContain("Name of the billing");
        assertThat(output.getOut().split("A destination was changed", -1))
                .as("a change that names nothing is not logged")
                .hasSize(2);
        assertThat(output.getOut().split("A destination was paused", -1))
                .as("pausing what is paused is not logged")
                .hasSize(2);
        assertThat(output.getOut().split("A destination was resumed", -1))
                .as("resuming what is not paused is not logged")
                .hasSize(2);
        assertThat(output.getOut().indexOf("A destination was paused (id %s)".formatted(id)))
                .as("it was paused first, and resumed after that")
                .isLessThan(
                        output.getOut().indexOf("A destination was resumed (id %s)".formatted(id)));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatIsAskedOfADestinationThatDoesNotExistIsNotLoggedAsDone(CapturedOutput output) {
        assertNotFound(api.change(UNKNOWN_ID, "{\"name\": \"b\"}"), NO_SUCH_DESTINATION);
        assertNotFound(api.post(UNKNOWN_ID, "pause"), NO_SUCH_DESTINATION);
        assertNotFound(api.post(UNKNOWN_ID, "resume"), NO_SUCH_DESTINATION);
        assertNotFound(api.post(UNKNOWN_ID, "test"), NO_SUCH_DESTINATION);
        assertNotFound(api.delete(UNKNOWN_ID), NO_SUCH_DESTINATION);

        assertThat(output)
                .doesNotContain("A destination was changed")
                .doesNotContain("A destination was paused")
                .doesNotContain("A destination was resumed")
                .doesNotContain("A test request was sent")
                .doesNotContain("A destination was deleted");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void destinationThatCouldNotBeDeletedIsNotLoggedAsDeleted(CapturedOutput output) {
        String id = idOf(api.created(BILLING));
        data.connection(data.source("shop"), destinations.findById(uuid(id)).orElseThrow());

        assertThat(api.delete(id)).hasStatus(HttpStatus.CONFLICT);

        assertThat(output).doesNotContain("A destination was deleted");
    }

    // Helpers

    private static String body(String name, String url) {
        return JsonMapper.shared().createObjectNode().put("name", name).put("url", url).toString();
    }

    private static UUID uuid(String id) {
        return UUID.fromString(id);
    }

    private MockMvcTester.MockMvcRequestBuilder request(String method, String uri, String body) {
        MockMvcTester.MockMvcRequestBuilder request =
                mvc.method(HttpMethod.valueOf(method)).uri(uri);
        return body == null
                ? request
                : request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** A value of a row as it is stored, decrypted. */
    private String decrypted(Map<String, Object> row, String column) {
        String hex = (String) row.get(column);
        return cipher.decryptToString(new EncryptedValue(HexFormat.of().parseHex(hex)));
    }

    /** A pending delivery of a new event to the destination. */
    private Delivery delivery(String destinationId) {
        Source source = data.source("s-" + UUID.randomUUID());
        Destination destination = destinations.findById(uuid(destinationId)).orElseThrow();
        Event event = data.event(source, "POST", List.of(new Header("X-A", "1")), BODY);
        return data.delivery(event, data.connection(source, destination));
    }

    /** Sends a new event to the destination as the worker does, as the first attempt. */
    private AttemptResult send(String destinationId) {
        Delivery delivery = delivery(destinationId);
        Delivery claimed = data.claim(delivery.getId());
        Delivery loaded =
                deliveries.findClaimed(claimed.getId(), claimed.getAttemptCount()).orElseThrow();
        return sender.send(loaded, loaded.getEvent(), loaded.getDestination());
    }

    /** What a worker would take off the queue right now. */
    private List<Delivery> claimable() {
        return deliveries.claimDue(100, Duration.ofSeconds(30), Map.of());
    }

    private static JsonNode withoutPausedAndUpdated(JsonNode destination) {
        ObjectNode copy = (ObjectNode) destination.deepCopy();
        copy.remove("paused");
        copy.remove("updatedAt");
        return copy;
    }

    private static Map<String, Object> without(Map<String, Object> row, String... columns) {
        Map<String, Object> copy = new HashMap<>(row);
        for (String column : columns) {
            copy.remove(column);
        }
        return copy;
    }
}
