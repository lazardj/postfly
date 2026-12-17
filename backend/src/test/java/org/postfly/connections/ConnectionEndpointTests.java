package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.idOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.StubDestination.status;
import static org.postfly.connections.ConnectionApi.DEFAULT_POLICY;
import static org.postfly.connections.ConnectionApi.NEW_FIELD_NOT_TAKEN;
import static org.postfly.connections.ConnectionApi.NOTHING_AT_THIS_URL;
import static org.postfly.connections.ConnectionApi.NO_SUCH_CONNECTION;
import static org.postfly.connections.ConnectionApi.between;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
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
import org.postfly.delivery.AttemptRunner;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.destinations.Destination;
import org.postfly.openapi.ServedDocument;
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

/**
 * The connections of the API over HTTP: creating, reading and deleting, what the events of a source
 * do through a connection that the API created, and who may. Changes are in {@link
 * ConnectionChangeTests}. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class ConnectionEndpointTests {

    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String RULES =
            """
            [{"path": "$.type", "op": "eq", "value": "invoice.paid"},
             {"header": "X-Shop-Topic", "op": "in", "value": ["orders", "invoices"]}]
            """;

    private static final String NO_SUCH_SOURCE = "There is no source with this id.";
    private static final String NO_SUCH_DESTINATION = "There is no destination with this id.";
    private static final String NEEDS_A_SOURCE =
            "A connection needs a source. Send its id as sourceId.";
    private static final String NEEDS_A_DESTINATION =
            "A connection needs a destination. Send its id as destinationId.";
    private static final String OPERATORS =
            "Rule 1: \"op\" must be one of eq, neq, in, contains, exists, gt, gte, lt, lte.";
    private static final String POLICY_FIELDS =
            " A retry policy has \"maxAttempts\", \"schedule\", \"jitter\" and \"retryOn4xx\".";
    private static final String RULE_FIELDS =
            " A rule has \"path\" or \"header\", \"op\" and \"value\".";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    @Autowired private AttemptRunner runner;

    @Autowired private DeliveryRepository deliveries;

    private final StubDestination stub = new StubDestination();
    private Cookie session;
    private ConnectionApi api;
    private Source source;
    private Destination destination;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new ConnectionApi(mvc, session, jdbc);
        source = data.source("orders");
        destination = data.destination(stub.url("/hooks"));
    }

    @AfterEach
    void cleanUp() {
        stub.close();
        data.deleteEverything();
    }

    /** A parameter that the list takes and the document does not name is one nobody finds. */
    @Test
    void openApiDocumentNamesTheParametersThatTheListTakes() {
        JsonNode document = ServedDocument.read(mvc, session);

        assertThat(ServedDocument.operation(document, "listConnections").queryParameters())
                .isEqualTo(ConnectionController.PARAMETERS)
                .containsExactly("destination", "source");
        for (JsonNode parameter :
                ServedDocument.operation(document, "listConnections").says().get("parameters")) {
            assertThat(parameter.propertyNames()).containsExactly("name", "in", "schema");
            assertThat(parameter.get("schema"))
                    .as("an id narrows the list")
                    .isEqualTo(json.readTree("{\"type\": \"string\", \"format\": \"uuid\"}"));
        }
    }

    // Creating a connection

    @Test
    void createsAConnectionWithWhatEveryConnectionStartsWith() {
        Instant before = Instant.now().minusSeconds(1);

        MvcTestResult result = api.create(between(source.getId(), destination.getId()));

        assertThat(result)
                .hasStatus(HttpStatus.CREATED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode created = bodyOf(result);
        assertThat(created.propertyNames())
                .containsExactly(
                        "id",
                        "sourceId",
                        "destinationId",
                        "name",
                        "filterRules",
                        "retryPolicy",
                        "enabled",
                        "createdAt",
                        "updatedAt");
        assertThat(created.get("sourceId").asString()).isEqualTo(source.getId().toString());
        assertThat(created.get("destinationId").asString())
                .isEqualTo(destination.getId().toString());
        assertThat(created.get("name").isNull()).isTrue();
        assertThat(created.get("filterRules")).isEqualTo(json.readTree("[]"));
        assertThat(created.get("retryPolicy")).isEqualTo(json.readTree(DEFAULT_POLICY));
        assertThat(created.get("retryPolicy").propertyNames())
                .as("in the order in which the guide has them")
                .containsExactly("maxAttempts", "schedule", "jitter", "retryOn4xx");
        assertThat(created.get("enabled").booleanValue()).isTrue();

        Map<String, Object> row = api.row(idOf(created));
        assertThat(row)
                .containsEntry("source_id", source.getId())
                .containsEntry("destination_id", destination.getId())
                .containsEntry("name", null)
                .containsEntry("filter_rules", null)
                .containsEntry("enabled", true);
        assertThat(json.readTree((String) row.get("retry_policy")))
                .as("stored with every field written out")
                .isEqualTo(json.readTree(DEFAULT_POLICY));
        Instant createdAt = Instant.parse(created.get("createdAt").asString());
        assertThat(createdAt)
                .isAfter(before)
                .isBefore(Instant.now().plusSeconds(1))
                .isEqualTo(((Timestamp) row.get("created_at")).toInstant());
        assertThat(Instant.parse(created.get("updatedAt").asString()))
                .isCloseTo(createdAt, within(1, ChronoUnit.SECONDS))
                .isEqualTo(((Timestamp) row.get("updated_at")).toInstant());
        assertThat(api.rows()).isEqualTo(1);
    }

    @Test
    void createsAConnectionWithEveryFieldGiven() {
        String policy =
                "{\"maxAttempts\": 3, \"schedule\": [\"5s\", \"1m\"], \"jitter\": 0,"
                        + " \"retryOn4xx\": true}";

        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                """
                                "name": "Orders to billing", "filterRules": %s,
                                "retryPolicy": %s, "enabled": false
                                """
                                        .formatted(RULES, policy)));

        assertThat(created.get("name").asString()).isEqualTo("Orders to billing");
        assertThat(created.get("filterRules")).isEqualTo(json.readTree(RULES));
        assertThat(created.get("retryPolicy").toString())
                .isEqualTo(
                        "{\"maxAttempts\":3,\"schedule\":[\"5s\",\"1m\"],\"jitter\":0.0,"
                                + "\"retryOn4xx\":true}");
        assertThat(created.get("enabled").booleanValue()).isFalse();
        Map<String, Object> row = api.row(idOf(created));
        assertThat(row).containsEntry("name", "Orders to billing").containsEntry("enabled", false);
        assertThat(json.readTree((String) row.get("filter_rules"))).isEqualTo(json.readTree(RULES));
        assertThat(json.readTree((String) row.get("retry_policy")).get("maxAttempts").intValue())
                .isEqualTo(3);
    }

    @Test
    void fieldThatIsSentAsNullGetsWhatAConnectionStartsWith() {
        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"name\": null, \"filterRules\": null, \"retryPolicy\": null,"
                                        + " \"enabled\": null"));

        assertThat(created.get("name").isNull()).isTrue();
        assertThat(created.get("filterRules")).isEqualTo(json.readTree("[]"));
        assertThat(created.get("retryPolicy")).isEqualTo(json.readTree(DEFAULT_POLICY));
        assertThat(created.get("enabled").booleanValue()).isTrue();
    }

    @Test
    void retryPolicyThatNamesSomeOfItsFieldsGetsTheOthersFromThePolicyOfANewConnection() {
        JsonNode some =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"retryPolicy\": {\"maxAttempts\": 3, \"schedule\": [\"120s\"]}"));
        JsonNode none =
                api.created(between(source.getId(), destination.getId(), "\"retryPolicy\": {}"));

        assertThat(some.get("retryPolicy"))
                .as("a wait is written in its largest unit")
                .isEqualTo(
                        json.readTree(
                                "{\"maxAttempts\": 3, \"schedule\": [\"2m\"], \"jitter\": 0.2,"
                                        + " \"retryOn4xx\": false}"));
        assertThat(json.readTree((String) api.row(idOf(some)).get("retry_policy")))
                .isEqualTo(some.get("retryPolicy"));
        assertThat(none.get("retryPolicy")).isEqualTo(json.readTree(DEFAULT_POLICY));
    }

    @Test
    void emptyListOfFilterRulesIsNoRules() {
        JsonNode created =
                api.created(between(source.getId(), destination.getId(), "\"filterRules\": []"));

        assertThat(created.get("filterRules")).isEqualTo(json.readTree("[]"));
        assertThat(api.row(idOf(created))).containsEntry("filter_rules", null);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {
                "  Orders to billing  |Orders to billing",
                "Bücher → Rechnung|Bücher → Rechnung",
                "|",
                "   |",
                // Spaces of other kinds, as a text that was copied can have them.
                "\u2003Orders\u2003|Orders",
                "\u2003 \u2003|",
            })
    void nameIsStoredWithoutTheSpacesAroundItAndAnEmptyOneIsNoName(String given, String stored) {
        String name = given == null ? "" : given;

        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"name\": " + json.writeValueAsString(name)));

        if (stored == null) {
            assertThat(created.get("name").isNull()).isTrue();
        } else {
            assertThat(created.get("name").asString()).isEqualTo(stored);
        }
        assertThat(api.row(idOf(created))).containsEntry("name", stored);
    }

    @Test
    void nameCanHaveAHundredCharactersAndNotOneMore() {
        // Characters that take two chars each, so that it shows what is counted.
        String hundred = "𝄞".repeat(100);

        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"name\": \"%s\"".formatted(hundred)));

        assertThat(created.get("name").asString()).isEqualTo(hundred);
        assertRefused(
                api.create(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"name\": \"%s\"".formatted(hundred + "a"))),
                "name",
                "The name can have up to 100 characters.");
        assertThat(api.rows()).isEqualTo(1);
    }

    @Test
    void sameSourceAndDestinationCanBeConnectedTwice() {
        JsonNode first =
                api.created(between(source.getId(), destination.getId(), "\"name\": \"A\""));
        JsonNode second =
                api.created(between(source.getId(), destination.getId(), "\"name\": \"B\""));

        assertThat(idOf(first)).isNotEqualTo(idOf(second));
        assertThat(api.rows()).isEqualTo(2);
    }

    @Test
    void idsOfTheSourceAndTheDestinationAreTakenInCapitalsToo() {
        JsonNode created =
                api.created(
                        between(
                                source.getId().toString().toUpperCase(Locale.ROOT),
                                destination.getId().toString().toUpperCase(Locale.ROOT)));

        assertThat(created.get("sourceId").asString()).isEqualTo(source.getId().toString());
        assertThat(created.get("destinationId").asString())
                .isEqualTo(destination.getId().toString());
    }

    @Test
    void answerToCreatingAConnectionIsTheAnswerToReadingItAfterwards() {
        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"name\": \"A\", \"filterRules\": %s, \"retryPolicy\": %s"
                                        .formatted(RULES, "{\"maxAttempts\": 2}")));

        assertThat(bodyOf(api.get(idOf(created)))).isEqualTo(created);
        assertThat(api.listed("")).containsExactly(created);
    }

    static Stream<Arguments> refusedNewConnections() {
        String both = "\"sourceId\": \"{s}\", \"destinationId\": \"{d}\"";
        return Stream.of(
                // The source
                Arguments.of("{\"destinationId\": \"{d}\"}", "sourceId", NEEDS_A_SOURCE),
                Arguments.of(
                        "{\"sourceId\": null, \"destinationId\": \"{d}\"}",
                        "sourceId",
                        NEEDS_A_SOURCE),
                Arguments.of(
                        "{\"sourceId\": 5, \"destinationId\": \"{d}\"}",
                        "sourceId",
                        "The value of sourceId must be text."),
                Arguments.of(
                        "{\"sourceId\": \"orders\", \"destinationId\": \"{d}\"}",
                        "sourceId",
                        NO_SUCH_SOURCE),
                Arguments.of(
                        "{\"sourceId\": \"\", \"destinationId\": \"{d}\"}",
                        "sourceId",
                        NO_SUCH_SOURCE),
                Arguments.of(
                        "{\"sourceId\": \"%s\", \"destinationId\": \"{d}\"}".formatted(UNKNOWN_ID),
                        "sourceId",
                        NO_SUCH_SOURCE),
                Arguments.of(
                        "{\"sourceId\": \"{d}\", \"destinationId\": \"{d}\"}",
                        "sourceId",
                        NO_SUCH_SOURCE),
                // The destination
                Arguments.of("{\"sourceId\": \"{s}\"}", "destinationId", NEEDS_A_DESTINATION),
                Arguments.of(
                        "{\"sourceId\": \"{s}\", \"destinationId\": null}",
                        "destinationId",
                        NEEDS_A_DESTINATION),
                Arguments.of(
                        "{\"sourceId\": \"{s}\", \"destinationId\": [\"{d}\"]}",
                        "destinationId",
                        "The value of destinationId must be text."),
                Arguments.of(
                        "{\"sourceId\": \"{s}\", \"destinationId\": \"https://billing.test/\"}",
                        "destinationId",
                        NO_SUCH_DESTINATION),
                Arguments.of(
                        "{\"sourceId\": \"{s}\", \"destinationId\": \"%s\"}".formatted(UNKNOWN_ID),
                        "destinationId",
                        NO_SUCH_DESTINATION),
                Arguments.of(
                        "{\"sourceId\": \"{s}\", \"destinationId\": \"{s}\"}",
                        "destinationId",
                        NO_SUCH_DESTINATION),
                Arguments.of("{}", "sourceId", NEEDS_A_SOURCE),
                // The name
                Arguments.of(
                        "{" + both + ", \"name\": 5}", "name", "The value of name must be text."),
                Arguments.of(
                        "{" + both + ", \"name\": \"one\\ntwo\"}",
                        "name",
                        "The name cannot have line breaks or other control characters."),
                // The filter rules
                Arguments.of(
                        "{" + both + ", \"filterRules\": {\"path\": \"$.a\", \"op\": \"exists\"}}",
                        "filterRules",
                        "The value of filterRules must be a list."),
                Arguments.of(
                        "{" + both + ", \"filterRules\": \"$.type == 'a'\"}",
                        "filterRules",
                        "The value of filterRules must be a list."),
                Arguments.of(
                        "{" + both + ", \"filterRules\": [\"$.type\"]}",
                        "filterRules",
                        "Rule 1: must be a JSON object."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"path\": \"$.type\", \"op\": \"equals\","
                                + " \"value\": \"a\"}]}",
                        "filterRules",
                        OPERATORS),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"path\": \"$.a\", \"op\": \"exists\"},"
                                + " {\"op\": \"exists\"}]}",
                        "filterRules",
                        "Rule 2: needs either \"path\" or \"header\"."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"path\": \"type\", \"op\": \"exists\"}]}",
                        "filterRules",
                        "Rule 1: \"path\" must start with $."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"path\": \"$.items[*].sku\","
                                + " \"op\": \"exists\"}]}",
                        "filterRules",
                        "Rule 1: \"path\" must select a single value by property names and list"
                                + " positions, such as $.data.items[0].name. Wildcards, filters,"
                                + " slices and functions are not supported."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"path\": \"$.a\", \"op\": \"gt\","
                                + " \"value\": \"1\"}]}",
                        "filterRules",
                        "Rule 1: \"value\" must be a number for gt."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"header\": \"X A\", \"op\": \"exists\"}]}",
                        "filterRules",
                        "Rule 1: \"header\" is not a valid header name."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"header\": \"X-A\", \"op\": \"eq\","
                                + " \"value\": 5}]}",
                        "filterRules",
                        "Rule 1: \"value\" must be a string when the rule is about a header."),
                Arguments.of(
                        "{"
                                + both
                                + ", \"filterRules\": [{\"path\": \"$.a\", \"operator\": \"eq\"}]}",
                        "filterRules",
                        "Rule 1: unknown field \"operator\"." + RULE_FIELDS),
                // The retry policy
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": []}",
                        "retryPolicy",
                        "The value of retryPolicy must be a JSON object."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": \"default\"}",
                        "retryPolicy",
                        "The value of retryPolicy must be a JSON object."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"maxAttempts\": 0}}",
                        "retryPolicy",
                        "\"maxAttempts\" must be a whole number from 1 to 100."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"maxAttempts\": 101}}",
                        "retryPolicy",
                        "\"maxAttempts\" must be a whole number from 1 to 100."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"schedule\": []}}",
                        "retryPolicy",
                        "\"schedule\" must be a list with at least one wait, such as [\"10s\","
                                + " \"2m\", \"1h\"]."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"schedule\": [\"soon\"]}}",
                        "retryPolicy",
                        "Every wait in \"schedule\" must be a whole number and a unit, in quotes:"
                                + " s, m, h or d, for example \"30s\"."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"schedule\": [\"31d\"]}}",
                        "retryPolicy",
                        "Every wait in \"schedule\" must be from 1 second to 30 days."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"jitter\": 2}}",
                        "retryPolicy",
                        "\"jitter\" must be a number from 0 to 1."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"retryOn4xx\": \"yes\"}}",
                        "retryPolicy",
                        "\"retryOn4xx\" must be true or false."),
                Arguments.of(
                        "{" + both + ", \"retryPolicy\": {\"backoff\": 2}}",
                        "retryPolicy",
                        "Unknown field \"backoff\"." + POLICY_FIELDS),
                // Enabled or not
                Arguments.of(
                        "{" + both + ", \"enabled\": \"yes\"}",
                        "enabled",
                        "The value of enabled must be true or false."),
                Arguments.of(
                        "{" + both + ", \"enabled\": 1}",
                        "enabled",
                        "The value of enabled must be true or false."),
                // Fields that the URL does not take
                Arguments.of(
                        "{" + both + ", \"id\": \"" + UNKNOWN_ID + "\"}",
                        "id",
                        NEW_FIELD_NOT_TAKEN),
                Arguments.of("{" + both + ", \"source\": \"{s}\"}", "source", NEW_FIELD_NOT_TAKEN),
                Arguments.of("{" + both + ", \"filter\": []}", "filter", NEW_FIELD_NOT_TAKEN),
                Arguments.of("{" + both + ", \"paused\": true}", "paused", NEW_FIELD_NOT_TAKEN),
                Arguments.of("{" + both + ", \"Name\": \"a\"}", "Name", NEW_FIELD_NOT_TAKEN));
    }

    @ParameterizedTest
    @MethodSource("refusedNewConnections")
    void newConnectionThatCannotBeUsedIsRefusedAsInputOfItsFieldAndNothingIsStored(
            String body, String field, String message) {
        MvcTestResult result =
                api.create(
                        body.replace("{s}", source.getId().toString())
                                .replace("{d}", destination.getId().toString()));

        assertRefused(result, field, message);
        assertThat(api.rows()).isZero();
    }

    @Test
    void connectionCanHaveAHundredFilterRulesAndNotOneMore() {
        String rule = "{\"path\": \"$.a\", \"op\": \"exists\"}";
        String hundred = "[" + (rule + ",").repeat(99) + rule + "]";
        String oneMore = "[" + (rule + ",").repeat(100) + rule + "]";

        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"filterRules\": " + hundred));

        assertThat(created.get("filterRules").size()).isEqualTo(100);
        assertRefused(
                api.create(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"filterRules\": " + oneMore)),
                "filterRules",
                "A connection can have up to 100 filter rules.");
        assertThat(api.rows()).isEqualTo(1);
    }

    /** More than 100 rules are counted before one of them is read. */
    @Test
    void tooManyFilterRulesAreRefusedAsTooManyAlsoWhenOneOfThemIsWrong() {
        String rule = "{\"path\": \"$.a\", \"op\": \"exists\"}";
        String tooMany = "[\"no rule\"," + (rule + ",").repeat(100) + rule + "]";

        assertRefused(
                api.create(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"filterRules\": " + tooMany)),
                "filterRules",
                "A connection can have up to 100 filter rules.");
    }

    /**
     * The database keeps the rules as JSON of its own kind, which has no place for this character.
     * It was refused there, and that was answered as a source or a destination that is gone.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"a\\u0000b\"}]",
                "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"\\u0000\"}]",
                "[{\"header\": \"X-A\", \"op\": \"in\", \"value\": [\"a\", \"b\\u0000\"]}]",
                "[{\"path\": \"$.a\", \"op\": \"eq\", \"value\": {\"k\": [{\"n\": \"\\u0000\"}]}}]",
                "[{\"path\": \"$.a\", \"op\": \"eq\", \"value\": {\"k\\u0000\": 1}}]",
                "[{\"path\": \"$['a\\u0000b']\", \"op\": \"exists\"}]",
                "[{\"path\": \"$.a\", \"op\": \"exists\"},"
                        + " {\"path\": \"$.b\", \"op\": \"eq\", \"value\": \"\\u0000\"}]",
            })
    void filterRulesWithANulCharacterAreRefusedAndSayWhy(String rules) {
        assertRefused(
                api.create(
                        between(source.getId(), destination.getId(), "\"filterRules\": " + rules)),
                "filterRules",
                "The filter rules cannot have a NUL character, which JSON writes as \\u0000.");
        assertThat(api.rows()).isZero();
    }

    /** The six characters of the escape, written out as a text, are no such character. */
    @Test
    void filterRulesCanHaveTheTextThatJsonWritesTheCharacterAs() {
        String rules = "[{\"path\": \"$.a\", \"op\": \"eq\", \"value\": \"a\\\\u0000b\"}]";

        JsonNode created =
                api.created(
                        between(source.getId(), destination.getId(), "\"filterRules\": " + rules));

        assertThat(created.get("filterRules").get(0).get("value").asString())
                .isEqualTo("a\\u0000b");
    }

    @Test
    void scheduleOfARetryPolicyCanHaveAHundredWaitsAndNotOneMore() {
        String policy = "\"retryPolicy\": {\"schedule\": [%s\"1h\"]}";

        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                policy.formatted("\"10s\", ".repeat(99))));

        assertThat(created.get("retryPolicy").get("schedule")).hasSize(100);
        assertRefused(
                api.create(
                        between(
                                source.getId(),
                                destination.getId(),
                                policy.formatted("\"10s\", ".repeat(100)))),
                "retryPolicy",
                "\"schedule\" can have up to 100 waits.");
        assertThat(api.rows()).isEqualTo(1);
    }

    @Test
    void filterRulesCanHave65536BytesOfJsonAndNotOneMore() {
        // What the rules are as JSON without spaces, with nothing in the value yet.
        String empty = "[{\"path\":\"$.a\",\"op\":\"eq\",\"value\":\"\"}]";
        int room = 64 * 1024 - empty.getBytes(StandardCharsets.UTF_8).length;
        String fits = "[{\"path\": \"$.a\", \"op\": \"eq\", \"value\": \"%s\"}]";

        JsonNode created =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"filterRules\": " + fits.formatted("a".repeat(room))));

        assertThat(created.get("filterRules").get(0).get("value").asString()).hasSize(room);
        assertRefused(
                api.create(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"filterRules\": " + fits.formatted("a".repeat(room + 1)))),
                "filterRules",
                "The filter rules are too long. Written as JSON, they can have up to 65536 bytes.");
        assertRefused(
                api.create(
                        between(
                                source.getId(),
                                destination.getId(),
                                // Two bytes each, so half as many characters are too long already.
                                "\"filterRules\": " + fits.formatted("é".repeat(room / 2 + 1)))),
                "filterRules",
                "The filter rules are too long. Written as JSON, they can have up to 65536 bytes.");
        assertThat(api.rows()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"connection\"", "5", "null", "true"})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        assertError(
                api.create(body),
                HttpStatus.BAD_REQUEST,
                "invalid_body",
                "The request body must be a JSON object.");
        assertThat(api.rows()).isZero();
    }

    /** A request can call a field anything. An answer repeats a name only if it is a plain one. */
    @Test
    void refusalDoesNotRepeatANameThatIsNotPlain() {
        String name = "<script>alert(1)</script>";
        String longName = "a".repeat(65);

        for (String unknown : List.of(name, longName)) {
            MvcTestResult policy =
                    api.create(
                            between(
                                    source.getId(),
                                    destination.getId(),
                                    "\"retryPolicy\": {\"%s\": 1}".formatted(unknown)));
            MvcTestResult rule =
                    api.create(
                            between(
                                    source.getId(),
                                    destination.getId(),
                                    "\"filterRules\": [{\"%s\": 1}]".formatted(unknown)));
            MvcTestResult field =
                    api.create(
                            between(
                                    source.getId(),
                                    destination.getId(),
                                    "\"%s\": 1".formatted(unknown)));

            assertRefused(policy, "retryPolicy", "Unknown field." + POLICY_FIELDS);
            assertRefused(rule, "filterRules", "Rule 1: unknown field." + RULE_FIELDS);
            assertRefused(field, null, NEW_FIELD_NOT_TAKEN);
        }
    }

    // What the events of a source do through a connection that the API created

    @Test
    void eventOfTheSourceGetsADeliveryThroughTheConnection() {
        JsonNode shop = created("/api/sources", "{\"name\": \"Shop\", \"verifier\": \"none\"}");
        JsonNode billing =
                created(
                        "/api/destinations",
                        "{\"name\": \"Billing\", \"url\": \"%s\"}".formatted(stub.url("/hooks")));
        String id = idOf(api.created(between(idOf(shop), idOf(billing))));

        UUID event = api.webhook(shop.get("slug").asString(), "{\"order\": 1042}");

        Map<String, Object> delivery = data.deliveryRow(api.delivery(event, id));
        assertThat(delivery)
                .containsEntry("state", "PENDING")
                .containsEntry("destination_id", UUID.fromString(idOf(billing)))
                .containsEntry("attempt_count", 0);

        runner.run(data.claim((UUID) delivery.get("id")));

        assertThat(stub.request().body())
                .isEqualTo("{\"order\": 1042}".getBytes(StandardCharsets.UTF_8));
        assertThat(api.deliveries(id)).containsExactly("SUCCEEDED");
    }

    @Test
    void eventThatTheFilterRulesMatchIsDeliveredAndOneThatTheyDoNotMatchIsFiltered() {
        String id =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"filterRules\": " + RULES)));

        UUID matches =
                api.webhook("orders", "{\"type\": \"invoice.paid\"}", "X-Shop-Topic", "invoices");
        UUID otherType =
                api.webhook("orders", "{\"type\": \"invoice.sent\"}", "X-Shop-Topic", "invoices");
        UUID otherTopic =
                api.webhook("orders", "{\"type\": \"invoice.paid\"}", "X-Shop-Topic", "refunds");
        UUID noJson = api.webhook("orders", "type=invoice.paid", "X-Shop-Topic", "invoices");

        assertThat(data.deliveryRow(api.delivery(matches, id))).containsEntry("state", "PENDING");
        for (UUID filtered : List.of(otherType, otherTopic, noJson)) {
            assertThat(data.deliveryRow(api.delivery(filtered, id)))
                    .containsEntry("state", "FILTERED");
        }
    }

    @Test
    void connectionThatIsCreatedDisabledGetsNoDeliveries() {
        String id =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"enabled\": false")));

        api.webhook("orders", "{}");

        assertThat(api.deliveries(id)).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM events").query(Long.class).single())
                .as("the event is stored all the same")
                .isEqualTo(1);
    }

    @Test
    void eventOfASourceWithSeveralConnectionsGoesThroughEachOfThem() {
        Destination other = data.destination("https://other.test/hooks");
        String first = idOf(api.created(between(source.getId(), destination.getId())));
        String second = idOf(api.created(between(source.getId(), other.getId())));
        String third = idOf(api.created(between(source.getId(), other.getId())));
        String ofAnotherSource =
                idOf(api.created(between(data.source("invoices").getId(), other.getId())));

        UUID event = api.webhook("orders", "{}");

        assertThat(
                        jdbc.sql(
                                        "SELECT connection_id FROM deliveries WHERE event_id = ?"
                                                + " ORDER BY id")
                                .param(event)
                                .query(UUID.class)
                                .list())
                .containsExactly(
                        UUID.fromString(first), UUID.fromString(second), UUID.fromString(third));
        assertThat(api.deliveries(ofAnotherSource)).isEmpty();
    }

    @Test
    void deliveryThatFailsGoesByTheRetryPolicyOfItsConnection() {
        stub.answer(status(500), status(500));
        String once =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"retryPolicy\": {\"maxAttempts\": 1}")));
        String inAnHour =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"retryPolicy\": {\"schedule\": [\"1h\"],"
                                                + " \"jitter\": 0}")));
        UUID event = api.webhook("orders", "{}");

        Map<UUID, Delivery> claimed =
                deliveries.claimDue(100, Duration.ofSeconds(30), Map.of()).stream()
                        .collect(Collectors.toMap(Delivery::getId, Function.identity()));
        runner.run(claimed.get(api.delivery(event, once)));
        runner.run(claimed.get(api.delivery(event, inAnHour)));

        assertThat(data.deliveryRow(api.delivery(event, once)))
                .containsEntry("state", "FAILED")
                .containsEntry("attempt_count", 1);
        Map<String, Object> retrying = data.deliveryRow(api.delivery(event, inAnHour));
        assertThat(retrying).containsEntry("state", "RETRYING").containsEntry("attempt_count", 1);
        assertThat(((Timestamp) retrying.get("next_attempt_at")).toInstant())
                .isCloseTo(Instant.now().plus(1, ChronoUnit.HOURS), within(1, ChronoUnit.MINUTES));
    }

    // Reading

    @Test
    void listIsEmptyWhileThereIsNoConnection() {
        MvcTestResult result = api.list();

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(result)).isEqualTo(json.readTree("{\"items\": []}"));
    }

    @Test
    void listHasEveryConnectionTheOldestFirstAsReadingItAnswers() {
        JsonNode first =
                api.created(between(source.getId(), destination.getId(), "\"name\": \"A\""));
        JsonNode second =
                api.created(
                        between(
                                source.getId(),
                                destination.getId(),
                                "\"name\": \"B\", \"filterRules\": " + RULES));
        JsonNode third =
                api.created(between(source.getId(), destination.getId(), "\"enabled\": false"));
        // In another order than they were created in, so that it shows what the list goes by.
        jdbc.sql(
                        """
                        WITH taken AS (DELETE FROM connections WHERE id = ? RETURNING *)
                        INSERT INTO connections SELECT * FROM taken
                        """)
                .param(UUID.fromString(idOf(first)))
                .update();

        JsonNode list = bodyOf(api.list());

        assertThat(list.propertyNames()).containsExactly("items");
        assertThat(list.get("items")).containsExactly(first, second, third);
        assertThat(bodyOf(api.get(idOf(second)))).isEqualTo(second);
    }

    @Test
    void listCanBeLimitedToTheConnectionsOfASourceOrToADestinationOrBoth() {
        Source invoices = data.source("invoices");
        Destination other = data.destination("https://other.test/hooks");
        JsonNode ordersToBilling = api.created(between(source.getId(), destination.getId()));
        JsonNode ordersToOther = api.created(between(source.getId(), other.getId()));
        JsonNode invoicesToOther = api.created(between(invoices.getId(), other.getId()));
        JsonNode disabled =
                api.created(between(invoices.getId(), other.getId(), "\"enabled\": false"));

        assertThat(api.listed("?source=" + source.getId()))
                .containsExactly(ordersToBilling, ordersToOther);
        assertThat(api.listed("?source=" + invoices.getId()))
                .as("enabled or not")
                .containsExactly(invoicesToOther, disabled);
        assertThat(api.listed("?destination=" + destination.getId()))
                .containsExactly(ordersToBilling);
        assertThat(api.listed("?destination=" + other.getId()))
                .containsExactly(ordersToOther, invoicesToOther, disabled);
        assertThat(api.listed("?source=%s&destination=%s".formatted(source.getId(), other.getId())))
                .containsExactly(ordersToOther);
        assertThat(
                        api.listed(
                                "?destination=%s&source=%s"
                                        .formatted(destination.getId(), invoices.getId())))
                .isEmpty();
        assertThat(api.listed("?source=" + source.getId().toString().toUpperCase(Locale.ROOT)))
                .containsExactly(ordersToBilling, ordersToOther);
    }

    @Test
    void listForAnIdThatNothingHasIsEmpty() {
        api.created(between(source.getId(), destination.getId()));

        assertThat(api.listed("?source=" + UNKNOWN_ID)).isEmpty();
        assertThat(api.listed("?destination=" + UNKNOWN_ID)).isEmpty();
        assertThat(api.listed("?source=" + destination.getId()))
                .as("the id of a destination is not the id of a source")
                .isEmpty();
        assertThat(api.listed("?source=%s&destination=%s".formatted(source.getId(), UNKNOWN_ID)))
                .isEmpty();
    }

    /** A list of every connection would look like the answer to what was asked. */
    @ParameterizedTest
    @CsvSource({
        "?source=orders, source",
        "?source=, source",
        "?destination=https://billing.test/hooks, destination",
        "?destination=0193a6b2, destination",
        "?source=0193a6b2-7c1e-7000-8000-000000000001&destination=billing, destination",
        "?source=orders&destination=billing, source",
    })
    void listForSomethingThatIsNoIdIsRefused(String query, String parameter) {
        api.created(between(source.getId(), destination.getId()));

        assertRefused(
                api.list(query), parameter, "The value of %s must be an id.".formatted(parameter));
    }

    /** One of each is what the URL takes. */
    @ParameterizedTest
    @CsvSource({
        "?source={s}&source={s}, source",
        "?source={s}&source={d}, source",
        "?destination={d}&source={s}&destination={d}, destination",
    })
    void listForTwoSourcesOrTwoDestinationsAtOnceIsRefused(String query, String parameter) {
        api.created(between(source.getId(), destination.getId()));

        assertRefused(
                api.list(filled(query, UNKNOWN_ID)),
                parameter,
                "The request can have %s once.".formatted(parameter));
    }

    /** A list of every connection would look like the answer to what was asked. */
    @ParameterizedTest
    @CsvSource({
        "?sourceId={s}, sourceId",
        "?destinationId={d}, destinationId",
        "?Source={s}, Source",
        "?source={s}&enabled=true, enabled",
        "?name=Billing, name",
        "?limit=5, limit",
        "?page=2, page",
    })
    void listWithAParameterThatItDoesNotTakeIsRefusedByItsName(String query, String parameter) {
        api.created(between(source.getId(), destination.getId()));

        assertRefused(
                api.list(filled(query, UNKNOWN_ID)),
                parameter,
                "The request has a parameter that this URL does not take. It takes: destination,"
                        + " source.");
    }

    @Test
    void nameOfAParameterIsNotRepeatedUnlessItIsPlain() {
        MvcTestResult result =
                mvc.get()
                        .uri(java.net.URI.create("/api/connections?%3Cscript%3E=1"))
                        .cookie(session)
                        .exchange();

        assertRefused(
                result,
                null,
                "The request has a parameter that this URL does not take. It takes: destination,"
                        + " source.");
        assertThat(textOf(result)).doesNotContain("script");
    }

    @Test
    void readingAConnectionThatDoesNotExistIs404() {
        api.created(between(source.getId(), destination.getId()));

        assertNotFound(api.get(UNKNOWN_ID), NO_SUCH_CONNECTION);
        assertNotFound(api.get(source.getId()), NO_SUCH_CONNECTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "1", "0193a6b2-7c1e-7000-8000", "null"})
    void urlWithSomethingThatIsNoIdIs404(String id) {
        assertNotFound(api.get(id), NOTHING_AT_THIS_URL);
        assertNotFound(api.change(id, "{\"name\": \"b\"}"), NOTHING_AT_THIS_URL);
        assertNotFound(api.delete(id), NOTHING_AT_THIS_URL);
    }

    @Test
    void answersAboutConnectionsAreNotKeptByABrowserOrAProxy() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));

        for (MvcTestResult result :
                List.of(api.list(), api.list("?source=" + source.getId()), api.get(id))) {
            assertThat(result).hasStatus(HttpStatus.OK);
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                    .contains("no-store");
        }
    }

    /**
     * A row that was written by hand, or by an earlier version, can have a policy that leaves
     * fields out or that cannot be used. The deliveries go by the policy of a new connection where
     * the stored one says nothing, and the answer shows what they go by.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{} | 8 | false",
                "{\"maxAttempts\": 3} | 3 | false",
                "{\"retryOn4xx\": true} | 8 | true",
                "{\"maxAttempts\": \"many\"} | 8 | false",
                "[] | 8 | false",
            })
    void storedRetryPolicyIsAnsweredAsTheDeliveriesGoByIt(
            String stored, int maxAttempts, boolean retryOn4xx) {
        UUID id = data.connection(source, destination).getId();
        jdbc.sql("UPDATE connections SET retry_policy = ?::jsonb WHERE id = ?")
                .params(stored, id)
                .update();

        JsonNode policy = bodyOf(api.get(id)).get("retryPolicy");

        assertThat(policy.propertyNames())
                .containsExactly("maxAttempts", "schedule", "jitter", "retryOn4xx");
        assertThat(policy.get("maxAttempts").intValue()).isEqualTo(maxAttempts);
        assertThat(policy.get("retryOn4xx").booleanValue()).isEqualTo(retryOn4xx);
        assertThat(policy.get("schedule")).isEqualTo(json.readTree(DEFAULT_POLICY).get("schedule"));
    }

    // Deleting

    @Test
    void deletingAConnectionRemovesItWithItsDeliveriesAndLeavesTheEvents() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        String kept = idOf(api.created(between(source.getId(), destination.getId())));
        UUID event = api.webhook("orders", "{}");
        assertThat(api.deliveries(id)).hasSize(1);

        MvcTestResult result = api.delete(id);

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(textOf(result)).isEmpty();
        assertNotFound(api.get(id), NO_SUCH_CONNECTION);
        assertThat(api.listed("")).extracting(ApiAnswers::idOf).containsExactly(kept);
        assertThat(api.deliveries(id)).isEmpty();
        assertThat(api.deliveries(kept)).containsExactly("PENDING");
        assertThat(jdbc.sql("SELECT id FROM events").query(UUID.class).list())
                .containsExactly(event);
        assertThat(jdbc.sql("SELECT count(*) FROM sources").query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM destinations").query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    void deletingAConnectionThatDoesNotExistIs404AndDeletesNothing() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));

        assertNotFound(api.delete(UNKNOWN_ID), NO_SUCH_CONNECTION);
        assertThat(api.delete(id)).hasStatus(HttpStatus.NO_CONTENT);
        assertNotFound(api.delete(id), NO_SUCH_CONNECTION);
        assertThat(api.rows()).isZero();
    }

    @Test
    void connectionGoesWithItsSource() {
        JsonNode shop = created("/api/sources", "{\"name\": \"Shop\", \"verifier\": \"none\"}");
        String id = idOf(api.created(between(idOf(shop), destination.getId())));
        String ofAnotherSource = idOf(api.created(between(source.getId(), destination.getId())));

        assertThat(
                        TestAdmin.signedIn(mvc.delete().uri("/api/sources/" + idOf(shop)), session)
                                .exchange())
                .hasStatus(HttpStatus.NO_CONTENT);

        assertNotFound(api.get(id), NO_SUCH_CONNECTION);
        assertThat(api.listed("")).extracting(ApiAnswers::idOf).containsExactly(ofAnotherSource);
    }

    @Test
    void destinationCanBeDeletedOnceItsConnectionsAreDeleted() {
        String first = idOf(api.created(between(source.getId(), destination.getId())));
        String second =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"enabled\": false")));
        String uri = "/api/destinations/" + destination.getId();

        assertThat(TestAdmin.signedIn(mvc.delete().uri(uri), session).exchange())
                .hasStatus(HttpStatus.CONFLICT);
        assertThat(api.listed("?destination=" + destination.getId()))
                .as("the connections that are in the way")
                .extracting(ApiAnswers::idOf)
                .containsExactly(first, second);
        assertThat(api.delete(first)).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(TestAdmin.signedIn(mvc.delete().uri(uri), session).exchange())
                .as("one connection is left")
                .hasStatus(HttpStatus.CONFLICT);
        assertThat(api.delete(second)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(TestAdmin.signedIn(mvc.delete().uri(uri), session).exchange())
                .hasStatus(HttpStatus.NO_CONTENT);
    }

    // Who may

    static Stream<Arguments> requests() {
        return Stream.of(
                Arguments.of("GET", "/api/connections", null, 200),
                Arguments.of("GET", "/api/connections?source={s}", null, 200),
                Arguments.of(
                        "POST",
                        "/api/connections",
                        "{\"sourceId\": \"{s}\", \"destinationId\": \"{d}\"}",
                        201),
                Arguments.of("GET", "/api/connections/{id}", null, 200),
                Arguments.of("PATCH", "/api/connections/{id}", "{\"name\": \"b\"}", 200),
                Arguments.of("DELETE", "/api/connections/{id}", null, 204));
    }

    @ParameterizedTest
    @MethodSource("requests")
    void apiKeyCanDoEverythingWithConnectionsAndNeedsNoCsrfToken(
            String method, String uri, String body, int status) {
        String key = TestAdmin.createKey(mvc, session);
        String id = idOf(api.created(between(source.getId(), destination.getId())));

        MvcTestResult result =
                request(method, filled(uri, id), filled(body, id))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result.getResponse().getStatus()).isEqualTo(status);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void nobodyGetsToTheConnectionsWithoutSigningInOrAKey(
            String method, String uri, String body, int status) {
        String id =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"name\": \"do-not-show\"")));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                TestAdmin.withCsrfToken(request(method, filled(uri, id), filled(body, id)))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result)).doesNotContain(id).doesNotContain("do-not-show");
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void keyThatWasRevokedGetsNowhere(String method, String uri, String body, int status) {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                request(method, filled(uri, id), filled(body, id))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void changeBySomeoneSignedInNeedsTheCsrfToken(
            String method, String uri, String body, int status) {
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                request(method, filled(uri, id), filled(body, id)).cookie(session).exchange();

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
    }

    @ParameterizedTest
    @CsvSource({
        "PUT, /api/connections",
        "DELETE, /api/connections",
        "PATCH, /api/connections",
        "PUT, /api/connections/{id}",
        "POST, /api/connections/{id}",
    })
    void urlOfTheConnectionsDoesNotTakeEveryMethod(String method, String uri) {
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                TestAdmin.signedIn(request(method, filled(uri, id), "{}"), session).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.row(id)).isEqualTo(before);
        assertThat(api.rows()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/connections/{id}/",
                "/api/connections/{id}/pause",
                "/api/connections/{id}/deliveries",
                "/api/connections/{id}/enable"
            })
    void urlBelowAConnectionThatTheApiDoesNotHaveIs404(String uri) {
        String id = idOf(api.created(between(source.getId(), destination.getId())));

        assertNotFound(
                mvc.get().uri(filled(uri, id)).cookie(session).exchange(), NOTHING_AT_THIS_URL);
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logNamesAConnectionByItsId(CapturedOutput output) {
        String id =
                idOf(
                        api.created(
                                between(
                                        source.getId(),
                                        destination.getId(),
                                        "\"name\": \"Name of the connection\"")));
        api.changed(id, "{\"filterRules\": %s, \"enabled\": false}".formatted(RULES));
        api.changed(id, "{}");
        assertRefused(api.change(id, "{\"name\": 5}"), "name", "The value of name must be text.");
        assertThat(api.delete(id)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(output)
                .contains("A connection was created (id %s)".formatted(id))
                .contains("A connection was changed (id %s): enabled, filterRules".formatted(id))
                .contains("A connection was deleted (id %s)".formatted(id))
                .doesNotContain("Name of the connection")
                .doesNotContain("invoice.paid");
        assertThat(output.getOut().split("A connection was changed", -1))
                .as("neither a change that names nothing nor one that is refused is logged")
                .hasSize(2);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatIsAskedOfAConnectionThatDoesNotExistIsNotLoggedAsDone(CapturedOutput output) {
        assertNotFound(api.change(UNKNOWN_ID, "{\"name\": \"b\"}"), NO_SUCH_CONNECTION);
        assertNotFound(api.delete(UNKNOWN_ID), NO_SUCH_CONNECTION);
        assertRefused(
                api.create(between(UNKNOWN_ID, destination.getId())), "sourceId", NO_SUCH_SOURCE);

        assertThat(output)
                .doesNotContain("A connection was created")
                .doesNotContain("A connection was changed")
                .doesNotContain("A connection was deleted");
    }

    // Helpers

    /** Creates a source or a destination through the API, as the admin, and returns the answer. */
    private JsonNode created(String uri, String body) {
        MvcTestResult result =
                TestAdmin.signedIn(mvc.post().uri(uri), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .exchange();
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return bodyOf(result);
    }

    /** A URI or a body with the ids of this test in it. */
    private String filled(String text, String connectionId) {
        return text == null
                ? null
                : text.replace("{id}", connectionId)
                        .replace("{s}", source.getId().toString())
                        .replace("{d}", destination.getId().toString());
    }

    private MockMvcTester.MockMvcRequestBuilder request(String method, String uri, String body) {
        MockMvcTester.MockMvcRequestBuilder request =
                mvc.method(HttpMethod.valueOf(method)).uri(uri);
        return body == null
                ? request
                : request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
