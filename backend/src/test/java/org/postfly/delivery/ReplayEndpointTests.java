package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.StubDestination.status;
import static org.postfly.delivery.RedeliveryApi.FIELDS_OF_A_DELIVERY;
import static org.postfly.delivery.RedeliveryApi.NOTHING_AT_THIS_URL;
import static org.postfly.delivery.RedeliveryApi.NO_SUCH_EVENT;
import static org.postfly.delivery.RedeliveryApi.UNKNOWN_ID;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.events.Event;
import org.postfly.sources.DedupeMode;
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

/**
 * The replay of an event over HTTP: which deliveries it stores, what it leaves alone, what it
 * refuses and who may ask for it. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class ReplayEndpointTests {

    private static final String FIELD = "connectionIds";

    private static final String NO_LIST = "The value of connectionIds must be a list.";
    private static final String NO_IDS =
            "The value of connectionIds must be a list of ids of connections.";
    private static final String EMPTY_LIST =
            "The value of connectionIds must name at least one connection. Leave the field out to"
                    + " replay through every enabled connection of the source.";
    private static final String TWICE = "The value of connectionIds names a connection twice.";
    private static final String NOT_OF_THE_SOURCE =
            "The value of connectionIds names a connection that the source of this event does not"
                    + " have.";
    private static final String DISABLED =
            "The value of connectionIds names a connection that is disabled. A replay goes through"
                    + " enabled connections only.";
    private static final String NOWHERE_TO_SEND =
            "The source of this event has no enabled connection, so there is nowhere to send the"
                    + " event.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private AttemptRunner runner;

    private final StubDestination stub = new StubDestination();
    private Cookie session;
    private RedeliveryApi api;
    private Source source;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new RedeliveryApi(mvc, session, jdbc);
        source = data.source("orders");
    }

    @AfterEach
    void cleanUp() {
        stub.close();
        data.deleteEverything();
    }

    // What a replay stores

    @Test
    void replayStoresANewDeliveryForEveryEnabledConnectionOfTheSource() {
        Connection first = data.connection(source, destination("a"));
        Connection second = data.connection(source, destination("b"));
        data.connection(source, destination("c"), null, false);
        data.connection(data.source("invoices"), destination("d"));
        Event event = data.event(source);
        UUID delivered = api.delivery(event.getId(), first, "SUCCEEDED");
        UUID failed = api.failed(event.getId(), second);

        MvcTestResult result = api.replay(event.getId(), null);

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode answer = bodyOf(result);
        assertThat(answer.propertyNames()).containsExactly("deliveries");
        assertThat(answer.get("deliveries")).hasSize(2);
        JsonNode toFirst = answer.get("deliveries").get(0);
        JsonNode toSecond = answer.get("deliveries").get(1);
        assertThat(toFirst.propertyNames()).containsExactly(FIELDS_OF_A_DELIVERY);
        assertThat(toFirst.get("connectionId").asString()).isEqualTo(first.getId().toString());
        assertThat(toFirst.get("destinationId").asString())
                .isEqualTo(first.getDestination().getId().toString());
        assertThat(toFirst.get("state").asString()).isEqualTo("PENDING");
        assertThat(toFirst.get("origin").asString()).isEqualTo("replay");
        assertThat(toFirst.get("replayOf").asString()).isEqualTo(delivered.toString());
        assertThat(toFirst.get("attemptCount").intValue()).isZero();
        assertThat(toFirst.get("nextAttemptAt").asString())
                .isEqualTo(toFirst.get("createdAt").asString());
        assertThat(toFirst.get("lastStatus").isNull()).isTrue();
        assertThat(toFirst.get("lastError").isNull()).isTrue();
        assertThat(toFirst.get("updatedAt").asString())
                .isEqualTo(toFirst.get("createdAt").asString());
        assertThat(toFirst.get("attempts").isArray()).isTrue();
        assertThat(toFirst.get("attempts")).isEmpty();
        assertThat(toSecond.get("connectionId").asString()).isEqualTo(second.getId().toString());
        assertThat(toSecond.get("destinationId").asString())
                .isEqualTo(second.getDestination().getId().toString());
        assertThat(toSecond.get("replayOf").asString()).isEqualTo(failed.toString());
        assertThat(api.deliveriesOf(event.getId()))
                .as("the deliveries of the event, the oldest first")
                .containsExactly(delivered, failed, idOf(toFirst), idOf(toSecond));
        assertThat(api.deliveries()).isEqualTo(4);
    }

    @Test
    void replayedDeliveryIsStoredAsOneThatIsDueAtOnce() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        UUID before = api.delivery(event.getId(), connection, "SUCCEEDED");

        JsonNode replayed = api.replayed(event.getId(), null).getFirst();

        Map<String, Object> row = api.row(idOf(replayed));
        assertThat(row.get("event_id")).isEqualTo(event.getId());
        assertThat(row.get("connection_id")).isEqualTo(connection.getId());
        assertThat(row.get("destination_id")).isEqualTo(connection.getDestination().getId());
        assertThat(row.get("state")).isEqualTo("PENDING");
        assertThat(row.get("origin")).isEqualTo("replay");
        assertThat(row.get("replay_of")).isEqualTo(before);
        assertThat(row.get("attempt_count")).isEqualTo(0);
        assertThat(row.get("locked_until")).isNull();
        assertThat(row.get("last_status")).isNull();
        assertThat(row.get("last_error")).isNull();
        assertThat(row.get("next_attempt_at")).isEqualTo(row.get("created_at"));
        assertThat(jdbc.sql("SELECT now()").query(OffsetDateTime.class).single())
                .as("due by the clock of the database")
                .isCloseTo(
                        ((Timestamp) row.get("next_attempt_at"))
                                .toInstant()
                                .atOffset(ZoneOffset.UTC),
                        within(1, ChronoUnit.MINUTES));
        assertThat(data.claim(idOf(replayed)).getAttemptCount())
                .as("a worker takes it as its first attempt")
                .isEqualTo(1);
    }

    /** The answer has the deliveries as the event shows them, so that a page can add them. */
    @Test
    void replayAnswersTheNewDeliveriesAsTheEventShowsThem() {
        data.connection(source, destination("a"));
        connectionWithRules("[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"x\"}]");
        Event event = data.event(source);

        JsonNode answer = bodyOf(api.replay(event.getId(), "{}"));

        JsonNode shown =
                bodyOf(mvc.get().uri("/api/events/" + event.getId()).cookie(session).exchange())
                        .get("deliveries");
        assertThat(answer.get("deliveries")).hasSize(2).isEqualTo(shown);
        assertThat(shown.get(1).get("state").asString()).isEqualTo("FILTERED");
    }

    @Test
    void replayLeavesEveryDeliveryAndEveryAttemptThatThereWasAsItWas() {
        Connection first = data.connection(source, destination("a"));
        Connection second = data.connection(source, destination("b"));
        Event event = data.event(source);
        Event another = data.event(source);
        api.failed(event.getId(), first);
        UUID retrying = api.delivery(event.getId(), second, "RETRYING");
        api.delivery(event.getId(), second, "IN_FLIGHT");
        api.repeatOf(retrying, "replay", "PENDING");
        api.failed(another.getId(), first);
        List<Map<String, Object>> before = api.history();
        long attempts = api.attempts();

        List<JsonNode> replayed = api.replayed(event.getId(), null);

        List<Map<String, Object>> after = api.history();
        assertThat(replayed).hasSize(2);
        assertThat(after).as("nothing was changed or taken away").containsAll(before);
        assertThat(after).as("two deliveries more, and nothing else").hasSize(before.size() + 2);
        assertThat(api.attempts()).as("a replay stores no attempt").isEqualTo(attempts);
        assertThat(api.deliveriesOf(another.getId())).hasSize(1);
    }

    // The filter rules

    /** A replay routes the event again. What counts is what the connections are like now. */
    @Test
    void replayGoesByTheFilterRulesThatAConnectionHasNow() {
        String paid = "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"order.paid\"}]";
        String test = "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"test\"}]";
        Connection letsItThroughNow = connectionWithRules(test);
        Connection keepsItOutNow = connectionWithRules(paid);
        Connection byAHeader =
                connectionWithRules(
                        "[{\"header\": \"x-topic\", \"op\": \"eq\", \"value\": \"orders\"}]");
        Event event =
                data.event(
                        source,
                        "POST",
                        List.of(new Header("X-Topic", "orders")),
                        "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8));
        UUID filteredThen = api.delivery(event.getId(), letsItThroughNow, "FILTERED");
        UUID deliveredThen = api.delivery(event.getId(), keepsItOutNow, "SUCCEEDED");

        List<JsonNode> replayed = api.replayed(event.getId(), null);

        assertThat(replayed).hasSize(3);
        assertThat(replayed.get(0).get("state").asString()).isEqualTo("PENDING");
        assertThat(replayed.get(0).get("replayOf").asString()).isEqualTo(filteredThen.toString());
        assertThat(replayed.get(1).get("state").asString()).isEqualTo("FILTERED");
        assertThat(replayed.get(1).get("origin").asString()).isEqualTo("replay");
        assertThat(replayed.get(1).get("replayOf").asString()).isEqualTo(deliveredThen.toString());
        assertThat(replayed.get(1).get("nextAttemptAt").isNull())
                .as("a filtered delivery is never due")
                .isTrue();
        assertThat(api.row(idOf(replayed.get(1))).get("next_attempt_at")).isNull();
        assertThat(replayed.get(2).get("state").asString()).isEqualTo("PENDING");
        assertThat(replayed.get(2).get("connectionId").asString())
                .isEqualTo(byAHeader.getId().toString());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void replayThroughAConnectionWhoseRulesCannotBeUsedIsFiltered(CapturedOutput output) {
        Connection broken =
                connectionWithRules("[{\"path\": \"$.type\", \"op\": \"sounds-like\"}]");
        Connection fine = data.connection(source, destination("b"));
        Event event = data.event(source);

        List<JsonNode> replayed = api.replayed(event.getId(), null);

        assertThat(replayed)
                .extracting(delivery -> delivery.get("state").asString())
                .containsExactly("FILTERED", "PENDING");
        assertThat(replayed.get(1).get("connectionId").asString())
                .isEqualTo(fine.getId().toString());
        assertThat(output.getOut())
                .contains("WARN")
                .contains("Connection " + broken.getId() + " has filter rules that cannot be used");
    }

    // The delivery that a replay repeats

    @Test
    void replayNamesTheLatestDeliveryThroughEachConnectionAsTheOneItRepeats() {
        Connection old = data.connection(source, destination("a"));
        Connection sinceThen = data.connection(source, destination("b"));
        Event event = data.event(source);
        Event another = data.event(source);
        UUID first = api.delivery(event.getId(), old, "SUCCEEDED");
        UUID second = api.repeatOf(first, "replay", "SUCCEEDED");
        api.delivery(another.getId(), old, "SUCCEEDED");
        api.delivery(another.getId(), sinceThen, "SUCCEEDED");
        // The table no longer has the deliveries in the order of their ids.
        data.storeDeliveriesAgainNewestFirst(List.of(first, second));
        jdbc.sql("UPDATE deliveries SET replay_of = ? WHERE id = ?").params(first, second).update();

        List<JsonNode> replayed = api.replayed(event.getId(), null);

        assertThat(replayed).hasSize(2);
        assertThat(replayed.get(0).get("replayOf").asString())
                .as("the latest of the two")
                .isEqualTo(second.toString());
        assertThat(replayed.get(1).get("replayOf").isNull())
                .as("the event never went through this connection")
                .isTrue();
        assertThat(api.row(idOf(replayed.get(1))).get("replay_of")).isNull();
    }

    /** A replay always sends. Whoever replays twice has the event sent twice. */
    @Test
    void secondReplayStoresDeliveriesOfItsOwnThatRepeatThoseOfTheFirst() {
        Connection first = data.connection(source, destination("a"));
        Connection second = data.connection(source, destination("b"));
        Event event = data.event(source);

        List<JsonNode> once = api.replayed(event.getId(), null);
        List<JsonNode> twice = api.replayed(event.getId(), null);

        assertThat(once).hasSize(2);
        assertThat(twice).hasSize(2);
        assertThat(twice.get(0).get("connectionId").asString()).isEqualTo(first.getId().toString());
        assertThat(twice.get(0).get("replayOf").asString()).isEqualTo(textIdOf(once.get(0)));
        assertThat(twice.get(1).get("connectionId").asString())
                .isEqualTo(second.getId().toString());
        assertThat(twice.get(1).get("replayOf").asString()).isEqualTo(textIdOf(once.get(1)));
        assertThat(api.deliveriesOf(event.getId()))
                .containsExactly(
                        idOf(once.get(0)),
                        idOf(once.get(1)),
                        idOf(twice.get(0)),
                        idOf(twice.get(1)));
    }

    // The connections that a request names

    @Test
    void replayGoesThroughTheConnectionsThatTheRequestNamesAndNoOthers() {
        Connection first = data.connection(source, destination("a"));
        Connection second = data.connection(source, destination("b"));
        Connection third = data.connection(source, destination("c"));
        Event event = data.event(source);

        List<JsonNode> replayed =
                api.replayed(
                        event.getId(),
                        "{\"connectionIds\": [\"%s\", \"%s\"]}"
                                .formatted(
                                        third.getId(),
                                        first.getId().toString().toUpperCase(Locale.ROOT)));

        assertThat(replayed)
                .as("in the order of the connections, the oldest first")
                .extracting(delivery -> delivery.get("connectionId").asString())
                .containsExactly(first.getId().toString(), third.getId().toString());
        assertThat(api.deliveriesOf(event.getId())).hasSize(2);
        assertThat(
                        jdbc.sql("SELECT count(*) FROM deliveries WHERE connection_id = ?")
                                .param(second.getId())
                                .query(Long.class)
                                .single())
                .isZero();
    }

    @Test
    void namedConnectionIsHeldAgainstItsFilterRulesToo() {
        Connection keepsItOut =
                connectionWithRules(
                        "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"other\"}]");
        Event event = data.event(source);

        List<JsonNode> replayed =
                api.replayed(
                        event.getId(),
                        "{\"connectionIds\": [\"%s\"]}".formatted(keepsItOut.getId()));

        assertThat(replayed).hasSize(1);
        assertThat(replayed.getFirst().get("state").asString()).isEqualTo("FILTERED");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"{}", "null", "{\"connectionIds\": null}", "  {\n}  "})
    void requestThatNamesNoConnectionReplaysThroughEveryEnabledOne(String body) {
        Connection first = data.connection(source, destination("a"));
        data.connection(source, destination("b"), null, false);
        Connection third = data.connection(source, destination("c"));
        Event event = data.event(source);

        List<JsonNode> replayed = api.replayed(event.getId(), body);

        assertThat(replayed)
                .extracting(delivery -> delivery.get("connectionId").asString())
                .containsExactly(first.getId().toString(), third.getId().toString());
    }

    static Stream<Arguments> listsThatCannotBeUsed() {
        return Stream.of(
                Arguments.of("\"{a}\"", NO_LIST),
                Arguments.of("5", NO_LIST),
                Arguments.of("true", NO_LIST),
                Arguments.of("{\"0\": \"{a}\"}", NO_LIST),
                Arguments.of("[]", EMPTY_LIST),
                Arguments.of("[5]", NO_IDS),
                Arguments.of("[null]", NO_IDS),
                Arguments.of("[\"\"]", NO_IDS),
                Arguments.of("[\"orders\"]", NO_IDS),
                Arguments.of("[\"{a}\", 5]", NO_IDS),
                Arguments.of("[[\"{a}\"]]", NO_IDS),
                Arguments.of("[{\"id\": \"{a}\"}]", NO_IDS),
                Arguments.of("[\"{a} \"]", NO_IDS),
                Arguments.of("[\"{a}\", \"{a}\"]", TWICE),
                Arguments.of("[\"{a}\", \"{b}\", \"{A}\"]", TWICE),
                Arguments.of("[\"{unknown}\"]", NOT_OF_THE_SOURCE),
                Arguments.of("[\"{other}\"]", NOT_OF_THE_SOURCE),
                Arguments.of("[\"{a}\", \"{other}\"]", NOT_OF_THE_SOURCE),
                Arguments.of("[\"{destination}\"]", NOT_OF_THE_SOURCE),
                Arguments.of("[\"{event}\"]", NOT_OF_THE_SOURCE),
                Arguments.of("[\"{disabled}\"]", DISABLED),
                Arguments.of("[\"{a}\", \"{disabled}\", \"{b}\"]", DISABLED));
    }

    @ParameterizedTest
    @MethodSource("listsThatCannotBeUsed")
    void listOfConnectionsThatCannotBeUsedIsRefusedAndNothingIsStored(String list, String message) {
        Connection a = data.connection(source, destination("a"));
        Connection b = data.connection(source, destination("b"));
        Connection disabled = data.connection(source, destination("c"), null, false);
        Connection other = data.connection(data.source("invoices"), destination("d"));
        Event event = data.event(source);
        String filled =
                list.replace("{a}", a.getId().toString())
                        .replace("{A}", a.getId().toString().toUpperCase(Locale.ROOT))
                        .replace("{b}", b.getId().toString())
                        .replace("{disabled}", disabled.getId().toString())
                        .replace("{other}", other.getId().toString())
                        .replace("{destination}", a.getDestination().getId().toString())
                        .replace("{event}", event.getId().toString())
                        .replace("{unknown}", UNKNOWN_ID);

        MvcTestResult result = api.replay(event.getId(), "{\"connectionIds\": " + filled + "}");

        assertRefused(result, FIELD, message);
        assertThat(api.deliveries()).as("nothing is stored").isZero();
    }

    /** The answer does not repeat an id of the request: the list can be long. */
    @Test
    void refusalOfAListDoesNotRepeatWhatTheRequestSent() {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result =
                api.replay(event.getId(), "{\"connectionIds\": [\"%s\"]}".formatted(UNKNOWN_ID));

        assertRefused(result, FIELD, NOT_OF_THE_SOURCE);
        assertThat(textOf(result)).doesNotContain(UNKNOWN_ID);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"connections\": []}",
                "{\"connectionId\": \"0193a6b2-7c1e-7000-8000-000000000001\"}",
                "{\"connectionIds\": null, \"all\": true}"
            })
    void fieldThatAReplayDoesNotTakeIsRefused(String body) {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result = api.replay(event.getId(), body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        JsonNode error = bodyOf(result).get("error");
        assertThat(error.get("code").asString()).isEqualTo("invalid_input");
        assertThat(error.get("message").asString())
                .isEqualTo(
                        "The request has a field that this URL does not take. It takes:"
                                + " connectionIds.");
        assertThat(api.deliveries()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"all\"", "5", "true", "{", "{\"connectionIds\": [}"})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result = api.replay(event.getId(), body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(api.deliveries()).isZero();
    }

    // Nowhere to send

    @Test
    void replayOfAnEventWhoseSourceHasNoConnectionIsRefused() {
        data.connection(data.source("invoices"), destination("a"));
        Event event = data.event(source);

        MvcTestResult result = api.replay(event.getId(), null);

        assertError(result, HttpStatus.CONFLICT, "no_enabled_connection", NOWHERE_TO_SEND);
        assertThat(api.deliveries()).isZero();
    }

    @Test
    void replayOfAnEventWhoseSourceHasOnlyDisabledConnectionsIsRefused() {
        Connection disabled = data.connection(source, destination("a"), null, false);
        Event event = data.event(source);
        api.delivery(event.getId(), disabled, "SUCCEEDED");

        MvcTestResult result = api.replay(event.getId(), "{}");

        assertError(result, HttpStatus.CONFLICT, "no_enabled_connection", NOWHERE_TO_SEND);
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    // What does not stand in the way

    @Test
    void eventOfASourceThatIsDisabledByNowCanBeReplayed() {
        Source disabled =
                data.source(
                        "old-shop",
                        "Old shop",
                        "none",
                        data.json("{}"),
                        null,
                        DedupeMode.NONE,
                        null,
                        false);
        data.connection(disabled, destination("a"));
        Event event = data.event(disabled);

        assertThat(api.replayed(event.getId(), null)).hasSize(1);
    }

    @Test
    void replayToAPausedDestinationWaitsInTheQueue() {
        Destination paused = destination("a");
        jdbc.sql("UPDATE destinations SET paused = true WHERE id = ?")
                .param(paused.getId())
                .update();
        data.connection(source, paused);
        Event event = data.event(source);

        JsonNode replayed = api.replayed(event.getId(), null).getFirst();

        assertThat(replayed.get("state").asString()).isEqualTo("PENDING");
        assertThat(api.row(idOf(replayed)).get("state")).isEqualTo("PENDING");
    }

    // An event that is not there

    @Test
    void replayOfAnEventThatIsNotThereIs404() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        String named = "{\"connectionIds\": [\"%s\"]}".formatted(connection.getId());

        assertNotFound(api.replay(UNKNOWN_ID, null), NO_SUCH_EVENT);
        assertNotFound(api.replay(UNKNOWN_ID, named), NO_SUCH_EVENT);
        assertNotFound(api.replay(source.getId(), null), NO_SUCH_EVENT);
        assertNotFound(api.replay(connection.getId(), "{}"), NO_SUCH_EVENT);
        assertThat(api.deliveriesOf(event.getId())).isEmpty();
        assertThat(api.deliveries()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "1", "0193a6b2-7c1e-7000-8000", "null", "latest"})
    void urlWithSomethingThatIsNoIdIs404(String id) {
        assertNotFound(api.replay(id, null), NOTHING_AT_THIS_URL);
    }

    @Test
    void idInTheUrlIsTakenInCapitalsToo() {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        assertThat(api.replayed(event.getId().toString().toUpperCase(Locale.ROOT), null))
                .hasSize(1);
    }

    // What the destination gets

    @Test
    void replayedEventReachesTheDestinationByteForByteAsADeliveryOfItsOwn() {
        Connection connection = data.connection(source, data.destination(stub.url("/hooks")));
        // Not valid UTF-8, and JSON that another program would write differently.
        byte[] body = {'{', '"', 'a', '"', ':', ' ', ' ', '1', '}', (byte) 0xff, 0, '\n'};
        Event event =
                data.event(
                        source,
                        "POST",
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("X-Topic", "orders")),
                        body);
        UUID original = data.delivery(event, connection).getId();
        stub.answer(status(200), status(200));
        runner.run(data.claim(original));

        UUID replay = idOf(api.replayed(event.getId(), null).getFirst());
        assertThat(stub.requests()).as("a replay sends nothing by itself").hasSize(1);
        runner.run(data.claim(replay));

        assertThat(stub.requests()).hasSize(2);
        StubDestination.Request first = stub.requests().get(0);
        StubDestination.Request second = stub.requests().get(1);
        assertThat(second.body()).isEqualTo(body);
        assertThat(second.method()).isEqualTo("POST");
        assertThat(second.header("X-Topic")).isEqualTo("orders");
        assertThat(second.header("Postfly-Event-Id")).isEqualTo(event.getId().toString());
        assertThat(first.header("Postfly-Delivery-Id")).isEqualTo(original.toString());
        assertThat(second.header("Postfly-Delivery-Id")).isEqualTo(replay.toString());
        assertThat(second.header("Postfly-Attempt")).isEqualTo("1");
        assertThat(second.header("Idempotency-Key"))
                .as("the same event through the same connection")
                .isEqualTo(event.getId() + ":" + connection.getId())
                .isEqualTo(first.header("Idempotency-Key"));
        assertThat(api.row(replay).get("state")).isEqualTo("SUCCEEDED");
        assertThat(api.row(original).get("state")).isEqualTo("SUCCEEDED");
    }

    // Who may

    @Test
    void apiKeyCanReplayAndNeedsNoCsrfToken() {
        String key = TestAdmin.createKey(mvc, session);
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/events/" + event.getId() + "/replay")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @Test
    void nobodyReplaysWithoutSigningInOrAKey() {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result =
                TestAdmin.withCsrfToken(mvc.post().uri("/api/events/" + event.getId() + "/replay"))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(api.deliveries()).isZero();
    }

    @Test
    void keyThatWasRevokedReplaysNothing() {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/events/" + event.getId() + "/replay")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(api.deliveries()).isZero();
    }

    @Test
    void replayBySomeoneSignedInNeedsTheCsrfToken() {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/events/" + event.getId() + "/replay")
                        .cookie(session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(api.deliveries()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "PATCH", "DELETE"})
    void urlOfAReplayTakesPostOnly(String method) {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method))
                                        .uri("/api/events/" + event.getId() + "/replay"),
                                session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.deliveries()).isZero();
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysWhatWasReplayedByItsIdAndNothingOfTheEvent(CapturedOutput output) {
        data.connection(source, destination("a"));
        data.connection(source, destination("b"));
        connectionWithRules("[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"other\"}]");
        Event event =
                data.event(
                        source,
                        "POST",
                        List.of(new Header("Authorization", "Bearer s3cret-of-the-sender")),
                        "{\"card\": \"4242-in-the-body\"}".getBytes(StandardCharsets.UTF_8));

        api.replayed(event.getId(), null);

        assertThat(output.getOut())
                .contains(
                        "Event "
                                + event.getId()
                                + " was replayed: 3 new deliveries, 1 of them"
                                + " filtered")
                .doesNotContain("4242-in-the-body")
                .doesNotContain("s3cret-of-the-sender")
                .doesNotContain(".test/hooks");
    }

    // Helpers

    private Destination destination(String name) {
        return data.destination("https://" + name + ".test/hooks");
    }

    /**
     * A connection of the source with these filter rules. They are stored as they are, without the
     * check that saving a connection normally does.
     */
    private Connection connectionWithRules(String rules) {
        return data.connection(
                source, destination("rules-" + UUID.randomUUID()), data.json(rules), true);
    }

    private static UUID idOf(JsonNode delivery) {
        return UUID.fromString(delivery.get("id").asString());
    }

    private static String textIdOf(JsonNode delivery) {
        return delivery.get("id").asString();
    }
}
