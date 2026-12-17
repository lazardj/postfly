package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.idOf;
import static org.postfly.StubDestination.status;
import static org.postfly.connections.ConnectionApi.CHANGED_FIELD_NOT_TAKEN;
import static org.postfly.connections.ConnectionApi.DEFAULT_POLICY;
import static org.postfly.connections.ConnectionApi.NO_SUCH_CONNECTION;
import static org.postfly.connections.ConnectionApi.between;

import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.delivery.AttemptRunner;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Changes to a connection over HTTP: a change takes the fields that it names and leaves the others,
 * and what it changes counts for the events and the attempts that come after it. These tests commit
 * their rows and clean up afterwards.
 */
@IntegrationTest
class ConnectionChangeTests {

    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String RULES =
            "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"invoice.paid\"}]";
    private static final String OTHER_RULES =
            "[{\"header\": \"X-Shop-Topic\", \"op\": \"exists\"}]";
    private static final String POLICY =
            "{\"maxAttempts\": 3, \"schedule\": [\"5s\", \"1m\"], \"jitter\": 0.5,"
                    + " \"retryOn4xx\": true}";

    private static final String KEPT_FOR_LIFE =
            "A connection keeps its source and its destination. To send the events of a source"
                    + " somewhere else, create another connection and delete this one.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    @Autowired private AttemptRunner runner;

    @Autowired private DeliveryRepository deliveries;

    private final StubDestination stub = new StubDestination();
    private ConnectionApi api;
    private Source source;
    private Destination destination;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        Cookie session = TestAdmin.setUp(mvc);
        api = new ConnectionApi(mvc, session, jdbc);
        source = data.source("orders");
        destination = data.destination(stub.url("/hooks"));
    }

    @AfterEach
    void cleanUp() {
        stub.close();
        data.deleteEverything();
    }

    // A change takes what it names

    static Stream<Arguments> changesOfOneField() {
        return Stream.of(
                Arguments.of("{\"name\": \"Renamed\"}", "name", "\"Renamed\""),
                Arguments.of("{\"name\": \"  Renamed  \"}", "name", "\"Renamed\""),
                Arguments.of(
                        "{\"filterRules\": %s}".formatted(OTHER_RULES), "filterRules", OTHER_RULES),
                Arguments.of(
                        "{\"retryPolicy\": {\"maxAttempts\": 5, \"schedule\": [\"90s\"],"
                                + " \"jitter\": 0, \"retryOn4xx\": false}}",
                        "retryPolicy",
                        "{\"maxAttempts\": 5, \"schedule\": [\"90s\"], \"jitter\": 0.0,"
                                + " \"retryOn4xx\": false}"),
                Arguments.of("{\"enabled\": false}", "enabled", "false"));
    }

    @ParameterizedTest
    @MethodSource("changesOfOneField")
    void changeOfOneFieldLeavesTheOthersAsTheyAre(String change, String field, String value) {
        String id = idOf(api.created(everything()));
        backdate(id);
        JsonNode before = bodyOf(api.get(id));

        MvcTestResult result = api.change(id, change);

        assertThat(result).hasStatus(HttpStatus.OK);
        JsonNode changed = bodyOf(result);
        assertThat(changed.get(field)).isEqualTo(json.readTree(value));
        assertThat(without(changed, field, "updatedAt"))
                .isEqualTo(without(before, field, "updatedAt"));
        assertThat(bodyOf(api.get(id))).as("as reading it answers afterwards").isEqualTo(changed);
    }

    @Test
    void changeOfSeveralFieldsTakesThemAll() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));

        JsonNode changed =
                api.changed(
                        id,
                        "{\"name\": \"Paid invoices\", \"filterRules\": %s, \"retryPolicy\": %s,"
                                        .formatted(RULES, POLICY)
                                + " \"enabled\": false}");

        assertThat(changed.get("name").asString()).isEqualTo("Paid invoices");
        assertThat(changed.get("filterRules")).isEqualTo(json.readTree(RULES));
        assertThat(changed.get("retryPolicy")).isEqualTo(json.readTree(POLICY));
        assertThat(changed.get("enabled").booleanValue()).isFalse();
        Map<String, Object> row = api.row(id);
        assertThat(row).containsEntry("name", "Paid invoices").containsEntry("enabled", false);
        assertThat(json.readTree((String) row.get("filter_rules"))).isEqualTo(json.readTree(RULES));
        assertThat(json.readTree((String) row.get("retry_policy")))
                .isEqualTo(json.readTree(POLICY));
    }

    @Test
    void changeMovesTheTimeOfTheLastChangeAndLeavesTheTimeOfCreation() {
        JsonNode before = api.created(between(source.getId(), destination.getId()));
        String id = idOf(before);
        backdate(id);
        Instant createdAt = ((Timestamp) api.row(id).get("created_at")).toInstant();

        JsonNode changed = api.changed(id, "{\"name\": \"Renamed\"}");

        assertThat(Instant.parse(changed.get("createdAt").asString())).isEqualTo(createdAt);
        assertThat(Instant.parse(changed.get("updatedAt").asString()))
                .isCloseTo(Instant.now(), within(10, ChronoUnit.SECONDS))
                .isEqualTo(((Timestamp) api.row(id).get("updated_at")).toInstant());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{ }"})
    void changeThatNamesNothingChangesNothing(String change) {
        JsonNode before = api.created(everything());
        String id = idOf(before);
        backdate(id);
        Map<String, Object> row = api.row(id);

        MvcTestResult result = api.change(id, change);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(api.row(id)).as("not even the time of the last change").isEqualTo(row);
        assertThat(bodyOf(result)).isEqualTo(bodyOf(api.get(id)));
    }

    // What null takes away

    @Test
    void nullTakesTheNameAndTheFilterRulesAwayAndPutsTheRetryPolicyBack() {
        String id = idOf(api.created(everything()));

        JsonNode changed =
                api.changed(id, "{\"name\": null, \"filterRules\": null, \"retryPolicy\": null}");

        assertThat(changed.get("name").isNull()).isTrue();
        assertThat(changed.get("filterRules")).isEqualTo(json.readTree("[]"));
        assertThat(changed.get("retryPolicy")).isEqualTo(json.readTree(DEFAULT_POLICY));
        assertThat(changed.get("enabled").booleanValue()).as("was not named").isFalse();
        Map<String, Object> row = api.row(id);
        assertThat(row).containsEntry("name", null).containsEntry("filter_rules", null);
        assertThat(json.readTree((String) row.get("retry_policy")))
                .isEqualTo(json.readTree(DEFAULT_POLICY));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"name\": \"\"} | name",
                "{\"name\": \"   \"} | name",
                "{\"filterRules\": []} | filter_rules",
            })
    void emptyNameAndEmptyListOfRulesTakeAwayAsNullDoes(String change, String column) {
        String id = idOf(api.created(everything()));

        api.changed(id, change);

        assertThat(api.row(id)).containsEntry(column, null);
    }

    @Test
    void connectionCannotBeWithoutSayingWhetherItIsEnabled() {
        String id = idOf(api.created(everything()));
        Map<String, Object> row = api.row(id);

        assertRefused(
                api.change(id, "{\"enabled\": null}"),
                "enabled",
                "The value of enabled must be true or false.");
        assertThat(api.row(id)).isEqualTo(row);
    }

    // What is replaced as a whole

    /** Not as headers of a destination are: what a policy is can be read, and sent as a whole. */
    @Test
    void retryPolicyIsReplacedAsAWholeAndNotFieldByField() {
        String id = idOf(api.created(everything()));

        JsonNode changed = api.changed(id, "{\"retryPolicy\": {\"retryOn4xx\": true}}");

        assertThat(changed.get("retryPolicy"))
                .as("the fields that the change left out are those of a new connection")
                .isEqualTo(
                        json.readTree(
                                "{\"maxAttempts\": 8, \"schedule\": [\"10s\", \"30s\", \"2m\","
                                        + " \"10m\", \"1h\", \"6h\", \"12h\"], \"jitter\": 0.2,"
                                        + " \"retryOn4xx\": true}"));
    }

    @Test
    void emptyRetryPolicyIsThePolicyOfANewConnection() {
        String id = idOf(api.created(everything()));

        assertThat(api.changed(id, "{\"retryPolicy\": {}}").get("retryPolicy"))
                .isEqualTo(json.readTree(DEFAULT_POLICY));
    }

    @Test
    void filterRulesAreReplacedAsAWhole() {
        String id = idOf(api.created(everything()));

        JsonNode changed = api.changed(id, "{\"filterRules\": %s}".formatted(OTHER_RULES));

        assertThat(changed.get("filterRules")).isEqualTo(json.readTree(OTHER_RULES));
        assertThat(json.readTree((String) api.row(id).get("filter_rules")))
                .isEqualTo(json.readTree(OTHER_RULES));
    }

    /** The database has no place for this character in the rules. It failed on the change. */
    @Test
    void filterRulesWithANulCharacterAreRefusedAndTheOldOnesStay() {
        String id = idOf(api.created(everything()));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                api.change(
                        id,
                        "{\"name\": \"Renamed\", \"filterRules\": [{\"path\": \"$.a\","
                                + " \"op\": \"eq\", \"value\": \"a\\u0000b\"}]}");

        assertRefused(
                result,
                "filterRules",
                "The filter rules cannot have a NUL character, which JSON writes as \\u0000.");
        assertThat(api.row(id)).isEqualTo(before);
    }

    // What a change cannot do

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"sourceId\": \"{other}\"} | sourceId",
                "{\"destinationId\": \"{other}\"} | destinationId",
                "{\"sourceId\": \"{s}\"} | sourceId",
                "{\"destinationId\": \"{d}\"} | destinationId",
                "{\"sourceId\": null} | sourceId",
                "{\"name\": \"Renamed\", \"destinationId\": \"{other}\"} | destinationId",
                "{\"sourceId\": \"{other}\", \"destinationId\": \"{other}\"} | sourceId",
            })
    void connectionKeepsItsSourceAndItsDestination(String change, String field) {
        String id = idOf(api.created(everything()));
        Map<String, Object> row = api.row(id);
        String other =
                field.equals("sourceId")
                        ? data.source("invoices").getId().toString()
                        : data.destination("https://other.test/hooks").getId().toString();

        MvcTestResult result =
                api.change(
                        id,
                        change.replace("{other}", other)
                                .replace("{s}", source.getId().toString())
                                .replace("{d}", destination.getId().toString()));

        assertRefused(result, field, KEPT_FOR_LIFE);
        assertThat(api.row(id)).isEqualTo(row);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"id\": \"0193a6b2-7c1e-7000-8000-000000000001\"} | id",
                "{\"createdAt\": \"2026-01-01T00:00:00Z\"} | createdAt",
                "{\"paused\": true} | paused",
                "{\"name\": \"Renamed\", \"filter\": []} | filter",
                "{\"Enabled\": false} | Enabled",
            })
    void fieldThatAChangeDoesNotTakeIsRefusedAndNothingChanges(String change, String field) {
        String id = idOf(api.created(everything()));
        Map<String, Object> row = api.row(id);

        assertRefused(api.change(id, change), field, CHANGED_FIELD_NOT_TAKEN);
        assertThat(api.row(id)).isEqualTo(row);
    }

    static Stream<Arguments> refusedChanges() {
        return Stream.of(
                Arguments.of("{\"name\": 5}", "name", "The value of name must be text."),
                Arguments.of(
                        "{\"name\": \"%s\"}".formatted("a".repeat(101)),
                        "name",
                        "The name can have up to 100 characters."),
                Arguments.of(
                        "{\"name\": \"one\\ttwo\"}",
                        "name",
                        "The name cannot have line breaks or other control characters."),
                Arguments.of(
                        "{\"filterRules\": {}}",
                        "filterRules",
                        "The value of filterRules must be a list."),
                Arguments.of(
                        "{\"filterRules\": [{\"path\": \"$.type\", \"op\": \"like\","
                                + " \"value\": \"a\"}]}",
                        "filterRules",
                        "Rule 1: \"op\" must be one of eq, neq, in, contains, exists, gt, gte, lt,"
                                + " lte."),
                Arguments.of(
                        "{\"filterRules\": [{\"path\": \"$.a\", \"op\": \"eq\"}]}",
                        "filterRules",
                        "Rule 1: \"value\" is missing."),
                Arguments.of(
                        "{\"retryPolicy\": []}",
                        "retryPolicy",
                        "The value of retryPolicy must be a JSON object."),
                Arguments.of(
                        "{\"retryPolicy\": {\"maxAttempts\": 1000}}",
                        "retryPolicy",
                        "\"maxAttempts\" must be a whole number from 1 to 100."),
                Arguments.of(
                        "{\"retryPolicy\": {\"schedule\": [\"10 seconds\"]}}",
                        "retryPolicy",
                        "Every wait in \"schedule\" must be a whole number and a unit, in quotes:"
                                + " s, m, h or d, for example \"30s\"."),
                Arguments.of(
                        "{\"enabled\": \"false\"}",
                        "enabled",
                        "The value of enabled must be true or false."),
                // One field that could be taken and one that cannot: nothing is taken.
                Arguments.of(
                        "{\"name\": \"Renamed\", \"retryPolicy\": {\"jitter\": 2}}",
                        "retryPolicy",
                        "\"jitter\" must be a number from 0 to 1."),
                Arguments.of(
                        "{\"enabled\": true, \"name\": \"Renamed\", \"filterRules\": [5]}",
                        "filterRules",
                        "Rule 1: must be a JSON object."),
                Arguments.of(
                        "{\"filterRules\": [], \"retryPolicy\": null, \"enabled\": 0}",
                        "enabled",
                        "The value of enabled must be true or false."));
    }

    @ParameterizedTest
    @MethodSource("refusedChanges")
    void changeThatCannotBeUsedIsRefusedAsInputOfItsFieldAndNothingChanges(
            String change, String field, String message) {
        String id = idOf(api.created(everything()));
        Map<String, Object> row = api.row(id);

        assertRefused(api.change(id, change), field, message);
        assertThat(api.row(id)).isEqualTo(row);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"enabled\"", "false", "null"})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        String id = idOf(api.created(everything()));
        Map<String, Object> row = api.row(id);

        assertError(
                api.change(id, body),
                HttpStatus.BAD_REQUEST,
                "invalid_body",
                "The request body must be a JSON object.");
        assertThat(api.row(id)).isEqualTo(row);
    }

    @Test
    void changeOfAConnectionThatDoesNotExistIs404AndChangesNoOther() {
        String id = idOf(api.created(everything()));
        Map<String, Object> row = api.row(id);

        assertNotFound(api.change(UNKNOWN_ID, "{\"name\": \"Renamed\"}"), NO_SUCH_CONNECTION);
        assertNotFound(api.change(source.getId(), "{\"enabled\": false}"), NO_SUCH_CONNECTION);
        assertThat(api.row(id)).isEqualTo(row);
    }

    @Test
    void changeOfOneConnectionLeavesTheOthersAlone() {
        String id = idOf(api.created(everything()));
        String other = idOf(api.created(everything()));
        Map<String, Object> row = api.row(other);

        api.changed(id, "{\"name\": null, \"filterRules\": null, \"enabled\": true}");

        assertThat(api.row(other)).isEqualTo(row);
    }

    // What a change means for the events

    @Test
    void changedFilterRulesCountForTheEventsThatArriveAfterTheChange() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        UUID before = api.webhook("orders", "{\"type\": \"invoice.sent\"}");

        api.changed(id, "{\"filterRules\": %s}".formatted(RULES));
        UUID noMatch = api.webhook("orders", "{\"type\": \"invoice.sent\"}");
        UUID match = api.webhook("orders", "{\"type\": \"invoice.paid\"}");
        api.changed(id, "{\"filterRules\": null}");
        UUID afterwards = api.webhook("orders", "{\"type\": \"invoice.sent\"}");

        assertThat(data.deliveryRow(api.delivery(before, id)))
                .as("what was to be delivered before the change still is")
                .containsEntry("state", "PENDING");
        assertThat(data.deliveryRow(api.delivery(noMatch, id))).containsEntry("state", "FILTERED");
        assertThat(data.deliveryRow(api.delivery(match, id))).containsEntry("state", "PENDING");
        assertThat(data.deliveryRow(api.delivery(afterwards, id)))
                .containsEntry("state", "PENDING");
        assertThat(api.deliveries(id))
                .as("a delivery that was filtered stays filtered")
                .containsExactly("PENDING", "FILTERED", "PENDING", "PENDING");
    }

    @Test
    void disabledConnectionGetsNoDeliveriesAndOneThatIsEnabledAgainGetsThemAgain() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        api.webhook("orders", "{\"n\": 1}");

        api.changed(id, "{\"enabled\": false}");
        api.webhook("orders", "{\"n\": 2}");
        assertThat(api.deliveries(id)).as("while it is disabled").containsExactly("PENDING");

        api.changed(id, "{\"enabled\": true}");
        api.webhook("orders", "{\"n\": 3}");
        assertThat(api.deliveries(id))
                .as("the event that came while it was disabled gets no delivery afterwards")
                .containsExactly("PENDING", "PENDING");
        assertThat(jdbc.sql("SELECT count(*) FROM events").query(Long.class).single()).isEqualTo(3);
    }

    /** What waits in the queue when a connection is disabled was routed before, and is sent. */
    @Test
    void deliveryThatWaitsIsStillSentAfterItsConnectionWasDisabled() {
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        UUID event = api.webhook("orders", "{\"n\": 1}");

        api.changed(id, "{\"enabled\": false}");
        runner.run(data.claim(api.delivery(event, id)));

        assertThat(stub.requests()).hasSize(1);
        assertThat(api.deliveries(id)).containsExactly("SUCCEEDED");
    }

    /** The policy that counts is the one of the moment an attempt has failed. */
    @Test
    void changedRetryPolicyCountsForADeliveryThatIsUnderWay() {
        stub.answer(status(500), status(500));
        String id = idOf(api.created(between(source.getId(), destination.getId())));
        UUID first = api.webhook("orders", "{\"n\": 1}");
        UUID second = api.webhook("orders", "{\"n\": 2}");
        // Both attempts are under way before the policy changes.
        Map<UUID, Delivery> claimed = claimEverythingThatIsDue();

        runner.run(claimed.get(api.delivery(first, id)));
        assertThat(data.deliveryRow(api.delivery(first, id)))
                .as("by the policy of a new connection, a failed delivery is tried again")
                .containsEntry("state", "RETRYING");

        api.changed(id, "{\"retryPolicy\": {\"maxAttempts\": 1}}");
        runner.run(claimed.get(api.delivery(second, id)));

        assertThat(data.deliveryRow(api.delivery(second, id)))
                .as("by the changed policy, the first attempt is the last one")
                .containsEntry("state", "FAILED")
                .containsEntry("attempt_count", 1);
    }

    // Helpers

    /** The body for a connection that has something in every field. */
    private String everything() {
        return between(
                source.getId(),
                destination.getId(),
                "\"name\": \"Paid invoices\", \"filterRules\": %s, \"retryPolicy\": %s,"
                                .formatted(RULES, POLICY)
                        + " \"enabled\": false");
    }

    private static JsonNode without(JsonNode connection, String... fields) {
        ObjectNode copy = (ObjectNode) connection.deepCopy();
        for (String field : fields) {
            copy.remove(field);
        }
        return copy;
    }

    /** Moves the times of the row into the past, so that a change of updated_at shows. */
    private void backdate(String id) {
        jdbc.sql(
                        """
                        UPDATE connections
                        SET created_at = created_at - interval '1 hour',
                            updated_at = updated_at - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(UUID.fromString(id))
                .update();
    }

    /** Claims the deliveries that are due, as a worker does. They are returned by their ids. */
    private Map<UUID, Delivery> claimEverythingThatIsDue() {
        return deliveries.claimDue(100, Duration.ofSeconds(30), Map.of()).stream()
                .collect(Collectors.toMap(Delivery::getId, Function.identity()));
    }
}
