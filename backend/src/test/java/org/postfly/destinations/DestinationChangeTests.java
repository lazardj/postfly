package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.idOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.destinations.DestinationApi.FIELD_NOT_TAKEN;
import static org.postfly.destinations.DestinationApi.NO_SUCH_DESTINATION;

import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Changing a destination over HTTP: a request names the fields that change, and the others stay.
 * The headers are changed one by one. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class DestinationChangeTests {

    private static final String TOKEN = "Bearer tok_1234567890abcdef";
    private static final String SIGNING_SECRET = "sign_correct-horse-battery-staple";

    /** A destination with every field set. */
    private static final String BILLING =
            """
            {"name": "Billing", "url": "https://billing.test/hooks",
             "headers": {"Authorization": "%s", "X-Env": "production"},
             "signingSecret": "%s", "timeoutMs": 2500, "maxConcurrency": 3, "paused": true}
            """
                    .formatted(TOKEN, SIGNING_SECRET);

    private static final String BILLING_HEADERS =
            "{\"Authorization\":\"%s\",\"X-Env\":\"production\"}".formatted(TOKEN);

    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String GIVE_A_NAME = "Give the destination a name.";
    private static final String GIVE_A_URL =
            "Give the destination a URL, such as https://example.com/webhooks.";
    private static final String TIMEOUT =
            "The value of timeoutMs must be a whole number from 100 to 60000.";
    private static final String CONCURRENCY =
            "The value of maxConcurrency must be a whole number from 1 to 1000.";
    private static final String HEADERS_UNREADABLE =
            "The headers of this destination cannot be read, so they cannot be changed one by one."
                    + " They were stored with another POSTFLY_ENCRYPTION_KEY, or they were changed"
                    + " in the database. Send null for headers to take them all away, and set"
                    + " them again after that.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private SecretCipher cipher;

    @Autowired private JsonMapper json;

    @Autowired private DestinationRepository destinations;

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
        data.deleteEverything();
    }

    // A change changes what it names

    @Test
    void changeOfTheNameLeavesEverythingElseAsItIs() {
        JsonNode created = api.created(BILLING);
        String id = idOf(created);
        Map<String, Object> before = api.row(id);

        MvcTestResult result = api.change(id, "{\"name\": \"Invoices\"}");

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode changed = bodyOf(result);
        assertThat(changed.get("name").asString()).isEqualTo("Invoices");
        assertThat(without(changed, "name", "updatedAt"))
                .isEqualTo(without(created, "name", "updatedAt"));
        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry("name", "Invoices");
        assertThat(without(after, "name", "updated_at"))
                .as("also the encrypted values, bit for bit")
                .isEqualTo(without(before, "name", "updated_at"));
    }

    static Stream<Arguments> changesOfOneField() {
        return Stream.of(
                Arguments.of("{\"name\": \" Invoices \"}", "name", "Invoices"),
                Arguments.of(
                        "{\"url\": \" http://127.0.0.1:9000/in?a=b \"}",
                        "url",
                        "http://127.0.0.1:9000/in?a=b"),
                Arguments.of("{\"timeoutMs\": 100}", "timeout_ms", 100),
                Arguments.of("{\"timeoutMs\": 60000}", "timeout_ms", 60_000),
                Arguments.of("{\"timeoutMs\": 30000.0}", "timeout_ms", 30_000),
                Arguments.of("{\"maxConcurrency\": 1}", "max_concurrency", 1),
                Arguments.of("{\"maxConcurrency\": 1000}", "max_concurrency", 1000),
                Arguments.of("{\"paused\": false}", "paused", false));
    }

    @ParameterizedTest
    @MethodSource("changesOfOneField")
    void changeOfOneFieldChangesThatColumnAndNoOther(String body, String column, Object value) {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        api.changed(id, body);

        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry(column, value);
        assertThat(without(after, column, "updated_at"))
                .isEqualTo(without(before, column, "updated_at"));
    }

    @Test
    void oneChangeCanNameEveryField() {
        String id = idOf(api.created("{\"name\": \"a\", \"url\": \"https://a.test/\"}"));

        JsonNode changed = api.changed(id, BILLING);

        assertThat(changed.get("name").asString()).isEqualTo("Billing");
        assertThat(changed.get("url").asString()).isEqualTo("https://billing.test/hooks");
        assertThat(changed.get("headerNames"))
                .isEqualTo(json.readTree("[\"Authorization\", \"X-Env\"]"));
        assertThat(changed.get("signingSecretSet").booleanValue()).isTrue();
        assertThat(changed.get("signingSecretHint").asString()).isEqualTo("aple");
        assertThat(changed.get("timeoutMs").intValue()).isEqualTo(2500);
        assertThat(changed.get("maxConcurrency").intValue()).isEqualTo(3);
        assertThat(changed.get("paused").booleanValue()).isTrue();
        assertThat(storedHeaders(id)).isEqualTo(BILLING_HEADERS);
        assertThat(storedSecret(id)).isEqualTo(SIGNING_SECRET);
    }

    @Test
    void changeThatNamesNothingChangesNothing() {
        JsonNode created = api.created(BILLING);
        String id = idOf(created);
        Map<String, Object> before = api.row(id);

        JsonNode changed = api.changed(id, "{}");

        assertThat(changed).isEqualTo(created);
        assertThat(api.row(id)).as("not even the time of the last change").isEqualTo(before);
    }

    @Test
    void answerToAChangeIsTheAnswerToReadingTheDestinationAfterwards() {
        String id = idOf(api.created(BILLING));

        JsonNode changed =
                api.changed(
                        id,
                        "{\"name\": \"b\", \"url\": \"https://b.test/\", \"signingSecret\": null,"
                                + " \"headers\": {\"X-New\": \"1\"}, \"paused\": false}");

        assertThat(bodyOf(api.get(id))).isEqualTo(changed);
    }

    @Test
    void changeMovesTheTimeOfTheLastChangeAndNotTheTimeTheDestinationWasCreated() {
        JsonNode created = api.created(BILLING);
        String id = idOf(created);
        Map<String, Object> before = api.row(id);

        JsonNode changed = api.changed(id, "{\"name\": \"b\"}");

        assertThat(changed.get("createdAt")).isEqualTo(created.get("createdAt"));
        Map<String, Object> after = api.row(id);
        assertThat(after.get("created_at")).isEqualTo(before.get("created_at"));
        assertThat((Timestamp) after.get("updated_at"))
                .isAfter((Timestamp) before.get("updated_at"));
        assertThat(changed.get("updatedAt").asString())
                .isEqualTo(((Timestamp) after.get("updated_at")).toInstant().toString());
    }

    @Test
    void changeOfOneDestinationLeavesTheOthersAlone() {
        String id = idOf(api.created(BILLING));
        String other = idOf(api.created(BILLING.replace("Billing", "Other")));
        Map<String, Object> before = api.row(other);

        api.changed(
                id,
                "{\"name\": \"b\", \"url\": \"https://b.test/\", \"headers\": null,"
                        + " \"signingSecret\": null, \"timeoutMs\": 100, \"maxConcurrency\": 1,"
                        + " \"paused\": false}");

        assertThat(api.row(other)).isEqualTo(before);
    }

    @Test
    void changeOfADestinationThatDoesNotExistIs404AndChangesNoOtherDestination() {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        assertNotFound(api.change(UNKNOWN_ID, "{\"name\": \"b\"}"), NO_SUCH_DESTINATION);
        assertNotFound(api.change(UNKNOWN_ID, "{}"), NO_SUCH_DESTINATION);

        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    // What null does

    @Test
    void signingSecretThatIsSentAsNullIsTakenAway() {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        JsonNode changed = api.changed(id, "{\"signingSecret\": null}");

        assertThat(changed.get("signingSecretSet").booleanValue()).isFalse();
        assertThat(changed.get("signingSecretHint").isNull()).isTrue();
        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry("signing_secret_enc", null);
        assertThat(without(after, "signing_secret_enc", "updated_at"))
                .isEqualTo(without(before, "signing_secret_enc", "updated_at"));
    }

    @Test
    void headersThatAreSentAsNullAreAllTakenAway() {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        JsonNode changed = api.changed(id, "{\"headers\": null}");

        assertThat(changed.get("headerNames")).isEqualTo(json.readTree("[]"));
        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry("headers_enc", null);
        assertThat(without(after, "headers_enc", "updated_at"))
                .isEqualTo(without(before, "headers_enc", "updated_at"));
    }

    @Test
    void takingAwayWhatIsNotThereChangesNothing() {
        String id = idOf(api.created("{\"name\": \"a\", \"url\": \"https://a.test/\"}"));
        Map<String, Object> before = api.row(id);

        JsonNode changed = api.changed(id, "{\"headers\": null, \"signingSecret\": null}");

        assertThat(changed.get("headerNames").isEmpty()).isTrue();
        assertThat(changed.get("signingSecretSet").booleanValue()).isFalse();
        assertThat(api.row(id)).isEqualTo(before);
    }

    static Stream<Arguments> fieldsThatADestinationCannotBeWithout() {
        return Stream.of(
                Arguments.of("name", GIVE_A_NAME),
                Arguments.of("url", GIVE_A_URL),
                Arguments.of("timeoutMs", TIMEOUT),
                Arguments.of("maxConcurrency", CONCURRENCY),
                Arguments.of("paused", "The value of paused must be true or false."));
    }

    @ParameterizedTest
    @MethodSource("fieldsThatADestinationCannotBeWithout")
    void fieldThatADestinationCannotBeWithoutCannotBeSentAsNull(String field, String message) {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        assertRefused(api.change(id, "{\"%s\": null}".formatted(field)), field, message);

        assertThat(api.row(id)).isEqualTo(before);
    }

    // The signing secret

    @Test
    void signingSecretCanBeReplacedByAnotherOne() {
        String id = idOf(api.created(BILLING));

        JsonNode changed = api.changed(id, "{\"signingSecret\": \"another-secret-0123456789\"}");

        assertThat(changed.get("signingSecretSet").booleanValue()).isTrue();
        assertThat(changed.get("signingSecretHint").asString()).isEqualTo("6789");
        assertThat(storedSecret(id)).isEqualTo("another-secret-0123456789");
        assertThat(textOf(api.get(id))).doesNotContain("another-secret");
    }

    @Test
    void destinationWithoutASecretCanBeGivenOne() {
        String id = idOf(api.created("{\"name\": \"a\", \"url\": \"https://a.test/\"}"));

        JsonNode changed = api.changed(id, "{\"signingSecret\": \"%s\"}".formatted(SIGNING_SECRET));

        assertThat(changed.get("signingSecretSet").booleanValue()).isTrue();
        assertThat(storedSecret(id)).isEqualTo(SIGNING_SECRET);
    }

    @Test
    void signingSecretIsStoredAsItWasEntered() {
        String id = idOf(api.created("{\"name\": \"a\", \"url\": \"https://a.test/\"}"));
        String secret = "It's a \"secret\" with  spaces, \\ and 密钥";

        api.changed(id, json.createObjectNode().put("signingSecret", secret).toString());

        assertThat(storedSecret(id)).isEqualTo(secret);
    }

    // The headers, one by one

    @Test
    void headerThatIsNamedIsAddedAndTheOthersStay() {
        String id = idOf(api.created(BILLING));

        JsonNode changed = api.changed(id, "{\"headers\": {\"X-Team\": \"payments\"}}");

        assertThat(changed.get("headerNames"))
                .isEqualTo(json.readTree("[\"Authorization\", \"X-Env\", \"X-Team\"]"));
        assertThat(storedHeaders(id))
                .isEqualTo(
                        "{\"Authorization\":\"%s\",\"X-Env\":\"production\",%s}"
                                .formatted(TOKEN, "\"X-Team\":\"payments\""));
    }

    @Test
    void headerThatIsThereGetsItsNewValueWhereItStands() {
        String id = idOf(api.created(BILLING));

        JsonNode changed = api.changed(id, "{\"headers\": {\"Authorization\": \"Bearer new\"}}");

        assertThat(changed.get("headerNames"))
                .isEqualTo(json.readTree("[\"Authorization\", \"X-Env\"]"));
        assertThat(storedHeaders(id))
                .isEqualTo("{\"Authorization\":\"Bearer new\",\"X-Env\":\"production\"}");
    }

    @Test
    void headerIsReplacedWhateverTheCaseOfItsName() {
        String id = idOf(api.created(BILLING));

        JsonNode changed = api.changed(id, "{\"headers\": {\"authorization\": \"Bearer new\"}}");

        assertThat(changed.get("headerNames"))
                .as("one header, in the spelling of the change")
                .isEqualTo(json.readTree("[\"authorization\", \"X-Env\"]"));
        assertThat(storedHeaders(id))
                .isEqualTo("{\"authorization\":\"Bearer new\",\"X-Env\":\"production\"}");
    }

    @Test
    void headerThatIsSentAsNullIsTakenAwayAndTheOthersStay() {
        String id = idOf(api.created(BILLING));

        JsonNode changed = api.changed(id, "{\"headers\": {\"x-env\": null}}");

        assertThat(changed.get("headerNames")).isEqualTo(json.readTree("[\"Authorization\"]"));
        assertThat(storedHeaders(id)).isEqualTo("{\"Authorization\":\"%s\"}".formatted(TOKEN));
    }

    @Test
    void takingAwayTheLastHeaderLeavesTheDestinationWithoutHeaders() {
        String id = idOf(api.created(BILLING));

        JsonNode changed =
                api.changed(id, "{\"headers\": {\"Authorization\": null, \"X-Env\": null}}");

        assertThat(changed.get("headerNames")).isEqualTo(json.readTree("[]"));
        assertThat(api.row(id)).containsEntry("headers_enc", null);
    }

    @Test
    void takingAwayAHeaderThatIsNotThereLeavesTheOthersAsTheyAre() {
        String id = idOf(api.created(BILLING));

        JsonNode changed = api.changed(id, "{\"headers\": {\"X-Missing\": null}}");

        assertThat(changed.get("headerNames"))
                .isEqualTo(json.readTree("[\"Authorization\", \"X-Env\"]"));
        assertThat(storedHeaders(id)).isEqualTo(BILLING_HEADERS);
    }

    @Test
    void oneChangeCanSetReplaceAndTakeAwayHeaders() {
        String id = idOf(api.created(BILLING));

        JsonNode changed =
                api.changed(
                        id,
                        "{\"headers\": {\"X-Team\": \"payments\", \"Authorization\": null,"
                                + " \"X-Env\": \"staging\"}}");

        assertThat(changed.get("headerNames")).isEqualTo(json.readTree("[\"X-Env\", \"X-Team\"]"));
        assertThat(storedHeaders(id)).isEqualTo("{\"X-Env\":\"staging\",\"X-Team\":\"payments\"}");
    }

    @Test
    void headersOfAnEmptyObjectChangeNothing() {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        JsonNode changed = api.changed(id, "{\"headers\": {}}");

        assertThat(changed.get("headerNames"))
                .isEqualTo(json.readTree("[\"Authorization\", \"X-Env\"]"));
        assertThat(api.row(id)).as("not even the time of the last change").isEqualTo(before);
    }

    @Test
    void destinationWithoutHeadersCanBeGivenSome() {
        String id = idOf(api.created("{\"name\": \"a\", \"url\": \"https://a.test/\"}"));

        JsonNode changed = api.changed(id, "{\"headers\": {\"X-B\": \"2\", \"X-A\": \"café €\"}}");

        assertThat(changed.get("headerNames")).isEqualTo(json.readTree("[\"X-B\", \"X-A\"]"));
        assertThat(storedHeaders(id)).isEqualTo("{\"X-B\":\"2\",\"X-A\":\"café €\"}");
    }

    @Test
    void valueOfAHeaderIsStoredAsItWasEntered() {
        String id = idOf(api.created("{\"name\": \"a\", \"url\": \"https://a.test/\"}"));
        String value = "  Basic dXNlcjpwYXNz, \"quoted\" \\ and\ttab  ";

        api.changed(
                id,
                json.createObjectNode()
                        .set("headers", json.createObjectNode().put("Authorization", value))
                        .toString());

        assertThat(json.readTree(storedHeaders(id)).get("Authorization").asString())
                .isEqualTo(value);
    }

    @Test
    void changeOfOtherFieldsLeavesTheHeadersAsTheyAreStored() {
        String id = idOf(api.created(BILLING));
        Object before = api.row(id).get("headers_enc");

        api.changed(id, "{\"name\": \"b\", \"signingSecret\": \"another-secret-0123456789\"}");

        assertThat(api.row(id).get("headers_enc")).isEqualTo(before);
    }

    @Test
    void destinationWithFiftyHeadersTakesAChangeOfOneButNotOneMore() {
        ObjectNode fifty = json.createObjectNode();
        for (int i = 1; i <= 50; i++) {
            fifty.put("X-" + i, "v" + i);
        }
        String id =
                idOf(
                        api.created(
                                json.createObjectNode()
                                        .put("name", "a")
                                        .put("url", "https://a.test/")
                                        .set("headers", fifty)
                                        .toString()));
        Map<String, Object> before = api.row(id);

        assertRefused(
                api.change(id, "{\"headers\": {\"X-51\": \"v\"}}"),
                "headers",
                "A destination can have up to 50 headers.");
        assertThat(api.row(id)).isEqualTo(before);

        JsonNode replaced = api.changed(id, "{\"headers\": {\"x-7\": \"new\"}}");
        assertThat(replaced.get("headerNames").size()).isEqualTo(50);
        JsonNode swapped = api.changed(id, "{\"headers\": {\"X-51\": \"v\", \"X-8\": null}}");
        assertThat(swapped.get("headerNames").size()).isEqualTo(50);
        assertThat(swapped.get("headerNames").valueStream().map(JsonNode::asString).toList())
                .contains("x-7", "X-51")
                .doesNotContain("X-7", "X-8");
    }

    /** What is checked is what the destination would have: also the headers that stay. */
    @Test
    void headerThatWasStoredByHandAndCannotBeSentIsNamedWhenAnotherOneIsChanged() {
        Destination destination = data.destination();
        destination.setHeaders(cipher.encrypt("{\"Host\": \"elsewhere.test\", \"X-A\": \"1\"}"));
        destinations.saveAndFlush(destination);
        String id = destination.getId().toString();

        assertRefused(
                api.change(id, "{\"headers\": {\"X-B\": \"2\"}}"),
                "headers",
                "The destination's header Host cannot be set. Postfly decides it for every"
                        + " request.");

        JsonNode changed = api.changed(id, "{\"headers\": {\"X-B\": \"2\", \"Host\": null}}");
        assertThat(changed.get("headerNames")).isEqualTo(json.readTree("[\"X-A\", \"X-B\"]"));
    }

    // Headers that cannot be read

    @Test
    void headersThatCannotBeDecryptedCannotBeChangedOneByOne() {
        String id = idOf(api.created(BILLING));
        damageTheStoredHeaders();
        Map<String, Object> before = api.row(id);

        assertError(
                api.change(id, "{\"headers\": {\"X-Team\": \"payments\"}}"),
                HttpStatus.CONFLICT,
                "headers_unreadable",
                HEADERS_UNREADABLE);
        assertError(
                api.change(id, "{\"name\": \"b\", \"headers\": {\"X-Env\": null}}"),
                HttpStatus.CONFLICT,
                "headers_unreadable",
                HEADERS_UNREADABLE);

        assertThat(api.row(id)).as("nothing changed, not the name either").isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "[]", "{\"X-A\": 5}"})
    void storedHeadersThatAreNotWhatPostflyStoresCannotBeChangedOneByOne(String stored) {
        Destination destination = data.destination();
        destination.setHeaders(cipher.encrypt(stored));
        destinations.saveAndFlush(destination);

        assertError(
                api.change(destination.getId(), "{\"headers\": {\"X-Team\": \"payments\"}}"),
                HttpStatus.CONFLICT,
                "headers_unreadable",
                HEADERS_UNREADABLE);
    }

    @Test
    void headersThatCannotBeReadCanBeTakenAwayAndSetAgain() {
        String id = idOf(api.created(BILLING));
        damageTheStoredHeaders();

        JsonNode without = api.changed(id, "{\"headers\": null}");
        assertThat(without.get("headerNames")).isEqualTo(json.readTree("[]"));

        JsonNode again = api.changed(id, "{\"headers\": {\"Authorization\": \"Bearer new\"}}");
        assertThat(again.get("headerNames")).isEqualTo(json.readTree("[\"Authorization\"]"));
        assertThat(storedHeaders(id)).isEqualTo("{\"Authorization\":\"Bearer new\"}");
    }

    @Test
    void destinationWithHeadersThatCannotBeReadCanBeChangedInEverythingElse() {
        String id = idOf(api.created(BILLING));
        damageTheStoredHeaders();
        Object headers = api.row(id).get("headers_enc");

        JsonNode changed =
                api.changed(
                        id,
                        "{\"name\": \"b\", \"url\": \"https://b.test/\", \"paused\": false,"
                                + " \"headers\": {}}");

        assertThat(changed.get("name").asString()).isEqualTo("b");
        assertThat(changed.get("headerNames").isNull()).isTrue();
        assertThat(api.row(id).get("headers_enc")).isEqualTo(headers);
    }

    // A change that cannot be used

    static Stream<Arguments> changesThatCannotBeUsed() {
        return Stream.of(
                Arguments.of("{\"name\": \"\"}", "name", GIVE_A_NAME),
                Arguments.of("{\"name\": \"  \"}", "name", GIVE_A_NAME),
                Arguments.of("{\"name\": 5}", "name", "The value of name must be text."),
                Arguments.of(
                        "{\"name\": \"" + "n".repeat(101) + "\"}",
                        "name",
                        "The name can have up to 100 characters."),
                Arguments.of("{\"url\": \"\"}", "url", GIVE_A_URL),
                Arguments.of(
                        "{\"url\": \"billing.test/hooks\"}",
                        "url",
                        "The destination's URL must start with http:// or https://."),
                Arguments.of(
                        "{\"url\": \"https://billing.test/a b\"}",
                        "url",
                        "The destination's URL is not a valid URL."),
                Arguments.of(
                        "{\"url\": \"https://user@billing.test/\"}",
                        "url",
                        "The destination's URL has a user name or a password in it. Put them in"
                                + " the destination's headers instead."),
                Arguments.of(
                        "{\"url\": \"https://billing.test/" + "a".repeat(2000) + "\"}",
                        "url",
                        "The URL can have up to 2000 characters."),
                Arguments.of("{\"timeoutMs\": 99}", "timeoutMs", TIMEOUT),
                Arguments.of("{\"timeoutMs\": 60001}", "timeoutMs", TIMEOUT),
                Arguments.of("{\"timeoutMs\": \"5000\"}", "timeoutMs", TIMEOUT),
                Arguments.of("{\"maxConcurrency\": 0}", "maxConcurrency", CONCURRENCY),
                Arguments.of("{\"maxConcurrency\": 1001}", "maxConcurrency", CONCURRENCY),
                Arguments.of(
                        "{\"paused\": \"false\"}",
                        "paused",
                        "The value of paused must be true or false."),
                Arguments.of(
                        "{\"signingSecret\": \"\"}",
                        "signingSecret",
                        "The signing secret cannot be empty. For a destination whose requests are"
                                + " not signed, send null or leave the field out."),
                Arguments.of(
                        "{\"signingSecret\": \"secret \"}",
                        "signingSecret",
                        "The secret cannot start or end with a space, and it cannot have line"
                                + " breaks or other control characters."),
                Arguments.of(
                        "{\"headers\": []}",
                        "headers",
                        "The value of headers must be a JSON object."),
                Arguments.of(
                        "{\"headers\": {\"X-A\": true}}",
                        "headers",
                        "The value of the header X-A must be text, or null to take the header"
                                + " away."),
                Arguments.of(
                        "{\"headers\": {\"X-A\": \" \"}}",
                        "headers",
                        "The header X-A has no value. To take a header away, send null for it."),
                Arguments.of(
                        "{\"headers\": {\"Authorization\": \"a\", \"AUTHORIZATION\": \"b\"}}",
                        "headers",
                        "The request names the header AUTHORIZATION more than once."),
                Arguments.of(
                        "{\"headers\": {\"X-Ok\": \"1\", \"Idempotency-Key\": \"mine\"}}",
                        "headers",
                        "The destination's header Idempotency-Key cannot be set. Postfly decides"
                                + " it for every request."),
                Arguments.of(
                        "{\"headers\": {\"X-A\": \"one\\r\\ntwo\"}}",
                        "headers",
                        "The destination's header X-A has a line break or another control"
                                + " character in its value."),
                Arguments.of("{\"enabled\": false}", "enabled", FIELD_NOT_TAKEN),
                Arguments.of("{\"id\": \"" + UNKNOWN_ID + "\"}", "id", FIELD_NOT_TAKEN),
                Arguments.of("{\"headerNames\": []}", "headerNames", FIELD_NOT_TAKEN),
                Arguments.of("{\"updatedAt\": null}", "updatedAt", FIELD_NOT_TAKEN));
    }

    @ParameterizedTest
    @MethodSource("changesThatCannotBeUsed")
    void changeThatCannotBeUsedIsRefusedAsInputOfItsFieldAndNothingChanges(
            String body, String field, String message) {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        assertRefused(api.change(id, body), field, message);

        assertThat(api.row(id)).isEqualTo(before);
    }

    /** A change is made whole or not at all. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"headers\": {\"X-New\": \"1\", \"Host\": \"x\"}",
                "\"signingSecret\": \"\"",
                "\"url\": \"nowhere\"",
                "\"paused\": null",
                "\"unknown\": 1"
            })
    void changeWithOneFieldThatCannotBeUsedChangesNoneOfTheOthers(String wrong) {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                api.change(
                        id,
                        "{\"name\": \"Renamed\", \"maxConcurrency\": 9, \"timeoutMs\": 100, %s}"
                                .formatted(wrong));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"text\"", "5", "null"})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        String id = idOf(api.created(BILLING));
        Map<String, Object> before = api.row(id);

        assertThat(api.change(id, body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void refusalOfAChangeDoesNotRepeatASecretOrTheValueOfAHeader() {
        String id = idOf(api.created(BILLING));

        MvcTestResult secret =
                api.change(id, "{\"signingSecret\": \"do-not-repeat-this-secret \"}");
        MvcTestResult header =
                api.change(id, "{\"headers\": {\"X-A\": \"do-not-repeat\\nthis-token\"}}");

        assertThat(textOf(secret)).doesNotContain("do-not-repeat");
        assertThat(textOf(header)).doesNotContain("do-not-repeat");
    }

    // Helpers

    private String storedHeaders(Object id) {
        return decrypted((String) api.row(id).get("headers_enc"));
    }

    private String storedSecret(Object id) {
        return decrypted((String) api.row(id).get("signing_secret_enc"));
    }

    private String decrypted(String hex) {
        return cipher.decryptToString(new EncryptedValue(HexFormat.of().parseHex(hex)));
    }

    /** Turns one bit of every destination's headers over, as another encryption key does. */
    private void damageTheStoredHeaders() {
        jdbc.sql(
                        """
                        UPDATE destinations
                        SET headers_enc = set_byte(headers_enc, 20, get_byte(headers_enc, 20) # 1)
                        """)
                .update();
    }

    private static JsonNode without(JsonNode destination, String... fields) {
        ObjectNode copy = (ObjectNode) destination.deepCopy();
        for (String field : fields) {
            copy.remove(field);
        }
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
