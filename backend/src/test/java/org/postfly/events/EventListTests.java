package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.events.EventApi.NO_DELIVERIES;
import static org.postfly.events.EventApi.NO_SUCH_STATE;
import static org.postfly.events.EventApi.PARAMETER_NOT_TAKEN;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.openapi.ServedDocument;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The list of events over HTTP: what it shows of an event, its order, what limits it, how it goes
 * on page after page, and what it refuses. One event and its body are in {@link
 * EventEndpointTests}. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class EventListTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");
    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    @Autowired private EventRepository events;

    @LocalServerPort private int port;

    private Cookie session;
    private EventApi api;
    private Source source;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new EventApi(mvc, session, jdbc, events);
        source = data.source("orders");
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    /** A parameter that the list takes and the document does not name is one nobody finds. */
    @Test
    void openApiDocumentNamesTheParametersThatTheListTakes() {
        JsonNode document = ServedDocument.read(mvc, session);

        assertThat(ServedDocument.operation(document, "listEvents").queryParameters())
                .isEqualTo(EventController.PARAMETERS)
                .hasSize(7);
    }

    @Test
    void openApiDocumentSaysWhatEachParameterIsAndThatNoneIsNeeded() {
        JsonNode document = ServedDocument.read(mvc, session);
        JsonNode parameters =
                ServedDocument.operation(document, "listEvents").says().get("parameters");

        Map<String, JsonNode> schemas = new TreeMap<>();
        for (JsonNode parameter : parameters) {
            assertThat(parameter.propertyNames()).containsExactly("name", "in", "schema");
            schemas.put(parameter.get("name").stringValue(), parameter.get("schema"));
        }
        String id = "{\"type\": \"string\", \"format\": \"uuid\"}";
        String time = "{\"type\": \"string\", \"format\": \"date-time\"}";
        String text = "{\"type\": \"string\"}";
        assertThat(schemas)
                .isEqualTo(
                        Map.of(
                                "source", json.readTree(id),
                                "state",
                                        json.readTree(
                                                "{\"$ref\":"
                                                    + " \"#/components/schemas/DeliveryState\"}"),
                                "from", json.readTree(time),
                                "to", json.readTree(time),
                                "q", json.readTree(text),
                                "cursor", json.readTree(text),
                                "limit",
                                        json.readTree(
                                                """
                                                {"type": "integer", "minimum": 1, "maximum": 200,
                                                 "default": 50}
                                                """)));
    }

    // What a list shows

    @Test
    void listIsEmptyWhileThereIsNoEvent() {
        MvcTestResult result = api.list("");

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(result))
                .isEqualTo(json.readTree("{\"items\": [], \"nextCursor\": null}"));
    }

    @Test
    void eventIsListedWithWhatAListShowsOfIt() {
        Instant receivedAt = Instant.parse("2026-03-01T12:00:00.123456Z");
        UUID id =
                api.stored(
                        new NewEvent(
                                source.getId(),
                                "evt_1",
                                "PUT",
                                "/in/orders",
                                "a=1&b=two%20words",
                                List.of(new Header("X-Signature", "sha256=abc")),
                                "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8),
                                "application/json; charset=utf-8",
                                true),
                        receivedAt);

        JsonNode list = api.listed("");

        assertThat(list.propertyNames()).containsExactly("items", "nextCursor");
        assertThat(list.get("items")).hasSize(1);
        JsonNode item = list.get("items").get(0);
        assertThat(item.propertyNames())
                .containsExactly(
                        "id",
                        "sourceId",
                        "method",
                        "path",
                        "query",
                        "contentType",
                        "bodySize",
                        "verified",
                        "dedupeKey",
                        "receivedAt",
                        "deliveryCounts");
        assertThat(item.get("deliveryCounts").propertyNames())
                .containsExactly(
                        "total",
                        "pending",
                        "inFlight",
                        "retrying",
                        "succeeded",
                        "failed",
                        "filtered");
        assertThat(item)
                .isEqualTo(
                        json.readTree(
                                """
                                {"id": "%s", "sourceId": "%s", "method": "PUT",
                                 "path": "/in/orders", "query": "a=1&b=two%%20words",
                                 "contentType": "application/json; charset=utf-8",
                                 "bodySize": 22, "verified": true, "dedupeKey": "evt_1",
                                 "receivedAt": "2026-03-01T12:00:00.123456Z",
                                 "deliveryCounts": %s}
                                """
                                        .formatted(id, source.getId(), NO_DELIVERIES)));
    }

    @Test
    void eventWithoutWhatAnEventCanBeWithoutIsListedWithNulls() {
        api.stored(
                new NewEvent(
                        source.getId(),
                        null,
                        "POST",
                        "/in/orders",
                        null,
                        List.of(),
                        new byte[0],
                        null,
                        false),
                NOON);

        JsonNode item = api.listed("").get("items").get(0);

        assertThat(item.get("query").isNull()).isTrue();
        assertThat(item.get("contentType").isNull()).isTrue();
        assertThat(item.get("dedupeKey").isNull()).isTrue();
        assertThat(item.get("bodySize").isInt()).isTrue();
        assertThat(item.get("bodySize").intValue()).isZero();
        assertThat(item.get("verified").booleanValue()).isFalse();
    }

    @Test
    void listShowsNeitherHeadersNorBodies() {
        api.stored(
                new NewEvent(
                        source.getId(),
                        null,
                        "POST",
                        "/in/orders",
                        null,
                        List.of(
                                new Header("Authorization", "Bearer tok_s3cret"),
                                new Header("X-Shop", "value-of-a-header")),
                        "{\"card\": \"4242-in-the-body\"}".getBytes(StandardCharsets.UTF_8),
                        "application/json",
                        true),
                NOON);

        MvcTestResult result = api.list("");

        assertThat(textOf(result))
                .doesNotContain("tok_s3cret")
                .doesNotContain("value-of-a-header")
                .doesNotContain("X-Shop")
                .doesNotContain("4242-in-the-body");
        assertThat(bodyOf(result).get("items").get(0).has("headers")).isFalse();
        assertThat(bodyOf(result).get("items").get(0).has("body")).isFalse();
    }

    @Test
    void eventIsListedWithTheNumbersOfItsDeliveriesByTheirStates() {
        Connection connection = data.connection(source, data.destination());
        UUID quiet = api.stored(source, NOON);
        UUID busy = api.stored(source, NOON.plusSeconds(1));
        for (String state :
                List.of(
                        "PENDING",
                        "IN_FLIGHT",
                        "IN_FLIGHT",
                        "RETRYING",
                        "RETRYING",
                        "RETRYING",
                        "SUCCEEDED",
                        "SUCCEEDED",
                        "SUCCEEDED",
                        "SUCCEEDED",
                        "FAILED",
                        "FAILED",
                        "FAILED",
                        "FAILED",
                        "FAILED",
                        "FILTERED",
                        "FILTERED",
                        "FILTERED",
                        "FILTERED",
                        "FILTERED",
                        "FILTERED")) {
            api.delivery(busy, connection, state);
        }
        UUID done = api.stored(source, NOON.plusSeconds(2));
        api.delivery(done, connection, "SUCCEEDED");

        JsonNode items = api.listed("").get("items");

        assertThat(api.ids("")).containsExactly(done, busy, quiet);
        assertThat(items.get(0).get("deliveryCounts"))
                .isEqualTo(
                        json.readTree(
                                """
                                {"total": 1, "pending": 0, "inFlight": 0, "retrying": 0,
                                 "succeeded": 1, "failed": 0, "filtered": 0}
                                """));
        assertThat(items.get(1).get("deliveryCounts"))
                .isEqualTo(
                        json.readTree(
                                """
                                {"total": 21, "pending": 1, "inFlight": 2, "retrying": 3,
                                 "succeeded": 4, "failed": 5, "filtered": 6}
                                """));
        assertThat(items.get(2).get("deliveryCounts")).isEqualTo(json.readTree(NO_DELIVERIES));
    }

    // The order

    @Test
    void eventsComeTheNewestFirst() {
        UUID second = api.stored(source, NOON.plusSeconds(2));
        UUID first = api.stored(source, NOON.plusSeconds(1));
        UUID third = api.stored(source, NOON.plusSeconds(3));

        assertThat(api.ids("")).containsExactly(third, second, first);
    }

    @Test
    void eventsOfTheSameMomentComeByTheirIdsTheLargestFirst() {
        List<UUID> sameMoment = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            sameMoment.add(api.stored(source, NOON));
        }
        UUID later = api.stored(source, NOON.plus(1, ChronoUnit.MICROS));

        List<UUID> expected = new ArrayList<>();
        expected.add(later);
        expected.addAll(sameMoment.stream().sorted(Comparator.reverseOrder()).toList());
        assertThat(api.ids("")).containsExactlyElementsOf(expected);
    }

    // What limits a list

    @Test
    void listCanBeLimitedToTheEventsOfASource() {
        Source invoices = data.source("invoices");
        Source quiet = data.source("quiet");
        UUID order = api.stored(source, NOON);
        UUID invoice = api.stored(invoices, NOON.plusSeconds(1));
        UUID laterOrder = api.stored(source, NOON.plusSeconds(2));

        assertThat(api.ids("?source=" + source.getId())).containsExactly(laterOrder, order);
        assertThat(api.ids("?source=" + invoices.getId())).containsExactly(invoice);
        assertThat(api.ids("?source=" + source.getId().toString().toUpperCase(Locale.ROOT)))
                .containsExactly(laterOrder, order);
        assertThat(api.ids("?source=" + quiet.getId())).isEmpty();
        assertThat(api.ids("?source=" + UNKNOWN_ID)).as("an id that nothing has").isEmpty();
        assertThat(api.ids("?source=" + order))
                .as("the id of an event is not the id of a source")
                .isEmpty();
    }

    @Test
    void listCanBeLimitedToTheEventsWithADeliveryInAState() {
        Connection connection = data.connection(source, data.destination());
        UUID noDelivery = api.stored(source, NOON);
        UUID pending = api.stored(source, NOON.plusSeconds(1));
        api.delivery(pending, connection, "PENDING");
        UUID failedAndSucceeded = api.stored(source, NOON.plusSeconds(2));
        api.delivery(failedAndSucceeded, connection, "FAILED");
        api.delivery(failedAndSucceeded, connection, "SUCCEEDED");
        UUID failedTwice = api.stored(source, NOON.plusSeconds(3));
        api.delivery(failedTwice, connection, "FAILED");
        api.delivery(failedTwice, connection, "FAILED");
        UUID filtered = api.stored(source, NOON.plusSeconds(4));
        api.delivery(filtered, connection, "FILTERED");

        assertThat(api.ids("?state=FAILED")).containsExactly(failedTwice, failedAndSucceeded);
        assertThat(api.ids("?state=SUCCEEDED")).containsExactly(failedAndSucceeded);
        assertThat(api.ids("?state=PENDING")).containsExactly(pending);
        assertThat(api.ids("?state=FILTERED")).containsExactly(filtered);
        assertThat(api.ids("?state=IN_FLIGHT")).isEmpty();
        assertThat(api.ids("?state=RETRYING")).isEmpty();
        assertThat(api.ids("")).hasSize(5).contains(noDelivery);
    }

    /** What a list is asked for by is what an event shows its deliveries with. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED"})
    void stateOfAListIsTheStateThatADeliveryIsShownWith(String state) {
        Connection connection = data.connection(source, data.destination());
        UUID wanted = api.stored(source, NOON);
        api.delivery(wanted, connection, state);
        for (String other :
                List.of("PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED")) {
            if (!other.equals(state)) {
                api.delivery(api.stored(source, NOON.plusSeconds(1)), connection, other);
            }
        }

        assertThat(api.ids("?state=" + state)).containsExactly(wanted);
        assertThat(api.got(wanted).get("deliveries").get(0).get("state").asString())
                .isEqualTo(state);
    }

    @Test
    void listCanBeLimitedToTheEventsFromAMomentOnAndToBeforeAnother() {
        UUID justBefore = api.stored(source, NOON.minus(1, ChronoUnit.MICROS));
        UUID atNoon = api.stored(source, NOON);
        UUID justAfter = api.stored(source, NOON.plus(1, ChronoUnit.MICROS));
        UUID anHourLater = api.stored(source, NOON.plus(1, ChronoUnit.HOURS));

        assertThat(api.ids("?from=2026-03-01T12:00:00Z"))
                .as("from a moment on, with the moment")
                .containsExactly(anHourLater, justAfter, atNoon);
        assertThat(api.ids("?to=2026-03-01T12:00:00Z"))
                .as("to a moment, without the moment")
                .containsExactly(justBefore);
        assertThat(api.ids("?from=2026-03-01T12:00:00Z&to=2026-03-01T13:00:00Z"))
                .containsExactly(justAfter, atNoon);
        assertThat(api.ids("?from=2026-03-01T12:00:00.000001Z&to=2026-03-01T13:00:00.000001Z"))
                .containsExactly(anHourLater, justAfter);
        assertThat(api.ids("?from=2026-03-01T13:00:00%2B01:00"))
                .as("the same moment, written for another time zone")
                .containsExactly(anHourLater, justAfter, atNoon);
        assertThat(api.ids("?to=2026-03-01T07:00:00-05:00")).containsExactly(justBefore);
        assertThat(api.ids("?from=2026-03-01T12:00:00Z&to=2026-03-01T12:00:00Z"))
                .as("from a moment to the same moment is no time at all")
                .isEmpty();
        assertThat(api.ids("?from=2026-03-01T13:00:00Z&to=2026-03-01T12:00:00Z"))
                .as("the wrong way round is no time either, and no mistake")
                .isEmpty();
        assertThat(api.ids("?from=2027-01-01T00:00:00Z")).isEmpty();
    }

    @Test
    void searchFindsAnEventByItsDedupeKeyByTheValueOfAHeaderAndByItsId() {
        UUID byKey = api.stored(source, "evt_123", List.of(), NOON);
        UUID byHeader =
                api.stored(
                        source,
                        null,
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("X-GitHub-Delivery", "evt_123"),
                                new Header("User-Agent", "Shop Hooks/1.0 (+https://shop.test)")),
                        NOON.plusSeconds(1));
        UUID other = api.stored(source, "evt_1234", List.of(), NOON.plusSeconds(2));

        assertThat(api.ids("?q=evt_123")).containsExactly(byHeader, byKey);
        assertThat(api.ids("?q=%20evt_123%20"))
                .as("without the spaces around it")
                .containsExactly(byHeader, byKey);
        assertThat(api.ids("?q=" + encoded("Shop Hooks/1.0 (+https://shop.test)")))
                .containsExactly(byHeader);
        assertThat(api.ids("?q=" + other)).containsExactly(other);
        assertThat(api.ids("?q=" + other.toString().toUpperCase(Locale.ROOT)))
                .containsExactly(other);
        assertThat(api.ids("?q=evt_1234&source=" + source.getId())).containsExactly(other);
    }

    @Test
    void searchIsForAWholeValueInItsCase() {
        api.stored(
                new NewEvent(
                        source.getId(),
                        "Evt_9",
                        "PATCH",
                        "/in/orders",
                        "token=in-the-query",
                        List.of(new Header("X-Shop", "Value Of The Header")),
                        "in-the-body".getBytes(StandardCharsets.UTF_8),
                        "text/plain",
                        true),
                NOON);

        assertThat(api.ids("?q=Evt_9")).hasSize(1);
        assertThat(api.ids("?q=" + encoded("Value Of The Header"))).hasSize(1);
        for (String other :
                List.of(
                        "evt_9",
                        "Evt_",
                        "Value Of",
                        "value of the header",
                        "X-Shop",
                        "PATCH",
                        "/in/orders",
                        "in-the-query",
                        "in-the-body",
                        "text/plain",
                        "%",
                        "_vt_9",
                        UNKNOWN_ID)) {
            assertThat(api.ids("?q=" + encoded(other))).as(other).isEmpty();
        }
    }

    /**
     * What the API does not show of a header is still what the event was sent with. A signature
     * that someone has from the sender's side finds its event.
     */
    @Test
    void searchFindsAnEventByTheValueOfAHeaderThatIsShownWithoutIt() {
        UUID id =
                api.stored(
                        source,
                        null,
                        List.of(new Header("X-Hub-Signature-256", "sha256=0a1b2c")),
                        NOON);

        assertThat(api.ids("?q=sha256%3D0a1b2c")).containsExactly(id);
        assertThat(textOf(api.list("?q=sha256%3D0a1b2c"))).doesNotContain("0a1b2c");
    }

    @Test
    void searchCanHaveFiveHundredCharactersAndNotOneMore() {
        // Characters that take two chars each, so that it shows what is counted.
        String longest = "😀".repeat(500);
        UUID id = api.stored(source, null, List.of(new Header("X-Long", longest)), NOON);

        assertThat(api.ids("?q=" + encoded(longest))).containsExactly(id);
        assertThat(api.ids("?q=" + encoded("  " + longest + "  ")))
                .as("the spaces around it do not count")
                .containsExactly(id);
        assertRefused(
                api.list("?q=" + encoded(longest + "a")),
                "q",
                "The value of q can have up to 500 characters.");
    }

    @Test
    void limitsOfEveryKindApplyTogether() {
        Source invoices = data.source("invoices");
        Connection connection = data.connection(source, data.destination());
        List<Header> wanted = List.of(new Header("X-Topic", "paid"));
        UUID first = api.stored(source, null, wanted, NOON);
        api.delivery(first, connection, "FAILED");
        UUID second = api.stored(source, null, wanted, NOON.plusSeconds(1));
        api.delivery(second, connection, "FAILED");
        // Each of these is left out by one of the limits.
        api.delivery(api.stored(source, null, wanted, NOON.minusSeconds(1)), connection, "FAILED");
        api.delivery(api.stored(source, null, wanted, NOON.plusSeconds(2)), connection, "FAILED");
        api.delivery(
                api.stored(source, null, wanted, NOON.plusSeconds(1)), connection, "SUCCEEDED");
        api.delivery(
                api.stored(
                        source, null, List.of(new Header("X-Topic", "sent")), NOON.plusSeconds(1)),
                connection,
                "FAILED");
        api.stored(invoices, null, wanted, NOON.plusSeconds(1));

        String limits =
                "?source=%s&state=FAILED&q=paid&from=2026-03-01T12:00:00Z&to=2026-03-01T12:00:02Z"
                        .formatted(source.getId());

        assertThat(api.ids(limits)).containsExactly(second, first);
        JsonNode page = api.listed(limits + "&limit=1");
        assertThat(page.get("items")).hasSize(1);
        assertThat(api.ids(limits + "&limit=1&cursor=" + page.get("nextCursor").asString()))
                .containsExactly(first);
    }

    // Page after page

    @Test
    void pageHasFiftyEventsUnlessTheRequestSaysHowMany() {
        api.storedInBulk(source, 205, NOON);

        JsonNode byItself = api.listed("");
        JsonNode one = api.listed("?limit=1");
        JsonNode largest = api.listed("?limit=200");
        JsonNode rest = api.listed("?limit=200&cursor=" + largest.get("nextCursor").asString());

        assertThat(byItself.get("items")).hasSize(50);
        assertThat(byItself.get("nextCursor").isString()).isTrue();
        assertThat(one.get("items")).hasSize(1);
        assertThat(largest.get("items")).hasSize(200);
        assertThat(rest.get("items")).hasSize(5);
        assertThat(rest.get("nextCursor").isNull()).isTrue();
        assertThat(api.listed("?limit=50")).isEqualTo(byItself);
    }

    @Test
    void lastPageHasNoCursorAlsoWhenItIsFull() {
        UUID first = api.stored(source, NOON);
        UUID second = api.stored(source, NOON.plusSeconds(1));
        UUID third = api.stored(source, NOON.plusSeconds(2));

        JsonNode all = api.listed("?limit=3");
        JsonNode firstPage = api.listed("?limit=2");
        JsonNode secondPage =
                api.listed("?limit=2&cursor=" + firstPage.get("nextCursor").asString());

        assertThat(all.get("items")).hasSize(3);
        assertThat(all.get("nextCursor").isNull()).as("there is no fourth event").isTrue();
        assertThat(firstPage.get("items")).hasSize(2);
        assertThat(firstPage.get("nextCursor").asString()).matches("[A-Za-z0-9_-]+");
        assertThat(secondPage.get("items")).hasSize(1);
        assertThat(secondPage.get("nextCursor").isNull()).isTrue();
        assertThat(api.ids("?limit=2")).containsExactly(third, second);
        assertThat(api.ids("?limit=2&cursor=" + firstPage.get("nextCursor").asString()))
                .containsExactly(first);
    }

    /**
     * A cursor goes into a URL as it is. The times here make cursors of each length that there is,
     * so that one of them would need padding ({@code =}) if a cursor had any.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "2026-03-01T12:00:00Z",
                "2026-03-01T12:00:00.120Z",
                "2026-03-01T12:00:00.123456Z"
            })
    void cursorHasOnlyCharactersThatAUrlTakesAsTheyAre(String receivedAt) {
        UUID first = api.stored(source, Instant.parse(receivedAt));
        api.stored(source, Instant.parse(receivedAt).plusSeconds(1));

        String cursor = api.listed("?limit=1").get("nextCursor").asString();

        assertThat(cursor).matches("[A-Za-z0-9_-]+");
        assertThat(api.ids("?limit=1&cursor=" + cursor)).containsExactly(first);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 7, 30, 200})
    void pagesOneAfterTheOtherHaveEveryEventOnceInTheOrderOfTheList(int limit) {
        Source invoices = data.source("invoices");
        Random random = new Random(11);
        for (int i = 0; i < 30; i++) {
            // A few moments only, so that several events share each of them.
            api.stored(i % 3 == 0 ? invoices : source, NOON.plusSeconds(random.nextInt(5)));
        }
        List<UUID> expected = api.ids("?source=" + source.getId());

        List<UUID> paged = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            // A cursor that leads nowhere must fail this test and not keep it going for ever.
            assertThat(pages).as("pages that came with a cursor").isLessThan(expected.size());
            JsonNode page =
                    api.listed(
                            "?source=%s&limit=%d%s"
                                    .formatted(
                                            source.getId(),
                                            limit,
                                            cursor == null ? "" : "&cursor=" + cursor));
            for (JsonNode item : page.get("items")) {
                paged.add(UUID.fromString(item.get("id").asString()));
            }
            assertThat(page.get("items").size()).isLessThanOrEqualTo(limit);
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
            pages++;
        } while (cursor != null);

        assertThat(expected).hasSize(20);
        assertThat(paged).containsExactlyElementsOf(expected);
        assertThat(pages).isEqualTo((20 + limit - 1) / limit);
    }

    /** New events arrive all the time. They must not shift the pages that someone is reading. */
    @Test
    void eventThatArrivesWhileSomeonePagesDoesNotShiftThePages() {
        UUID first = api.stored(source, NOON);
        UUID second = api.stored(source, NOON.plusSeconds(1));
        UUID third = api.stored(source, NOON.plusSeconds(2));
        UUID fourth = api.stored(source, NOON.plusSeconds(3));
        JsonNode firstPage = api.listed("?limit=2");

        UUID arrived = api.stored(source, NOON.plusSeconds(4));

        assertThat(api.ids("?limit=2&cursor=" + firstPage.get("nextCursor").asString()))
                .containsExactly(second, first);
        assertThat(api.ids("?limit=2")).containsExactly(arrived, fourth);
        assertThat(firstPage.get("items").get(1).get("id").asString()).isEqualTo(third.toString());
    }

    @Test
    void listGoesOnAfterAnEventThatWasDeletedMeanwhile() {
        UUID first = api.stored(source, NOON);
        UUID second = api.stored(source, NOON.plusSeconds(1));
        UUID third = api.stored(source, NOON.plusSeconds(2));
        UUID fourth = api.stored(source, NOON.plusSeconds(3));
        JsonNode firstPage = api.listed("?limit=2");
        assertThat(firstPage.get("items").get(1).get("id").asString()).isEqualTo(third.toString());

        api.delete(third);

        assertThat(api.ids("?limit=2&cursor=" + firstPage.get("nextCursor").asString()))
                .containsExactly(second, first)
                .doesNotContain(fourth);
    }

    /** A cursor is a place in the list. What the list is limited by is said again every time. */
    @Test
    void cursorKeepsItsPlaceWhateverElseTheRequestAsksFor() {
        Source invoices = data.source("invoices");
        UUID oldInvoice = api.stored(invoices, NOON);
        UUID oldOrder = api.stored(source, NOON.plusSeconds(1));
        api.stored(invoices, NOON.plusSeconds(2));
        api.stored(source, NOON.plusSeconds(3));
        String cursor = api.listed("?limit=2").get("nextCursor").asString();

        assertThat(api.ids("?cursor=" + cursor)).containsExactly(oldOrder, oldInvoice);
        assertThat(api.ids("?cursor=%s&source=%s".formatted(cursor, invoices.getId())))
                .containsExactly(oldInvoice);
        assertThat(api.ids("?cursor=%s&limit=1".formatted(cursor))).containsExactly(oldOrder);
    }

    // What a list refuses

    /** A list of every event would look like the answer to what was asked. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "?page=2 | page",
                "?sourceId=0193a6b2-7c1e-7000-8000-000000000001 | sourceId",
                "?status=FAILED | status",
                "?Source=0193a6b2-7c1e-7000-8000-000000000001 | Source",
                "?query=evt_1 | query",
                "?search=evt_1 | search",
                "?since=2026-03-01T12:00:00Z | since",
                "?after=abc | after",
                "?limit=5&offset=10 | offset",
                "?sort=receivedAt | sort",
                "?destination=0193a6b2-7c1e-7000-8000-000000000001 | destination",
            })
    void parameterThatTheListDoesNotTakeIsRefusedByItsName(String query, String parameter) {
        api.stored(source, NOON);

        assertRefused(api.list(query), parameter, PARAMETER_NOT_TAKEN);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?%3Cscript%3E=1", "?a%20b=1", "?n%C3%A4me=1"})
    void nameOfAParameterIsNotRepeatedUnlessItIsPlain(String query) {
        MvcTestResult result = api.list(query);

        assertRefused(result, null, PARAMETER_NOT_TAKEN);
        assertThat(textOf(result)).doesNotContain("script").doesNotContain("näme");
    }

    @ParameterizedTest
    @CsvSource({
        "?q=a&q=b, q",
        "?q=a&q=a, q",
        "?limit=5&limit=5, limit",
        "?state=FAILED&state=SUCCEEDED, state",
        "?from=2026-03-01T12:00:00Z&source=a&from=2026-03-01T12:00:00Z, from",
    })
    void parameterThatIsThereTwiceIsRefused(String query, String parameter) {
        api.stored(source, NOON);

        assertRefused(
                api.list(query), parameter, "The request can have %s once.".formatted(parameter));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "?source=orders",
                "?source=",
                "?source",
                "?source=0193a6b2",
                "?source=0193a6b2-7c1e-7000-8000-00000000000g",
                "?source=null"
            })
    void sourceThatIsNoIdIsRefused(String query) {
        api.stored(source, NOON);

        assertRefused(api.list(query), "source", "The value of source must be an id.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "?state=failed",
                "?state=Failed",
                "?state=DONE",
                "?state=",
                "?state",
                "?state=FAILED,SUCCEEDED",
                "?state=%20FAILED",
                "?state=inFlight",
                "?state=IN-FLIGHT"
            })
    void stateThatADeliveryCannotBeInIsRefusedWithTheStatesThatThereAre(String query) {
        Connection connection = data.connection(source, data.destination());
        api.delivery(api.stored(source, NOON), connection, "FAILED");

        assertRefused(api.list(query), "state", NO_SUCH_STATE);
    }

    @ParameterizedTest
    @CsvSource({
        "?from=yesterday, from",
        "?from=, from",
        "?from=2026-03-01, from",
        "?from=2026-03-01T12:00:00, from",
        "?from=1772366400, from",
        "?to=now, to",
        "?to=2026-03-01%2012:00:00Z, to",
        "?to=2026-02-30T12:00:00Z, to",
        "?from=2026-03-01T12:00:00Z&to=12:00, to",
        "?from=%2B10000-01-01T00:00:00Z, from",
        "?to=0000-01-01T00:00:00Z, to",
    })
    void timeThatIsNoneIsRefused(String query, String parameter) {
        api.stored(source, NOON);

        assertRefused(
                api.list(query),
                parameter,
                "The value of %s must be a time with its time zone, such as 2026-01-31T12:00:00Z."
                        .formatted(parameter));
    }

    @ParameterizedTest
    @ValueSource(strings = {"?q=", "?q", "?q=%20", "?q=%20%20%09", "?limit=5&q="})
    void searchForNothingIsRefused(String query) {
        api.stored(source, NOON);

        assertRefused(api.list(query), "q", "The value of q cannot be empty.");
    }

    /** The database fails when it is asked for a text with this character. */
    @ParameterizedTest
    @ValueSource(strings = {"?q=%00", "?q=a%00b", "?q=evt_1%00", "?limit=5&q=%00evt_1"})
    void searchForATextWithANulCharacterIsRefused(String query) {
        api.stored(source, "evt_1", List.of(), NOON);

        assertRefused(api.list(query), "q", "The value of q cannot have a NUL character.");
    }

    @Test
    void searchForATextWithAnotherControlCharacterFindsWhatHasIt() {
        UUID withATab = api.stored(source, "a\tb", List.of(), NOON);
        api.stored(source, "a b", List.of(), NOON);

        assertThat(api.ids("?q=a%09b")).containsExactly(withATab);
        assertThat(api.ids("?q=a%01b")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "?limit=0",
                "?limit=201",
                "?limit=1000000",
                "?limit=-1",
                "?limit=%2B5",
                "?limit=1.0",
                "?limit=ten",
                "?limit=",
                "?limit",
                "?limit=5%20",
                "?limit=99999999999999999999"
            })
    void limitThatIsNoWholeNumberFromOneToTwoHundredIsRefused(String query) {
        api.stored(source, NOON);

        assertRefused(
                api.list(query),
                "limit",
                "The value of limit must be a whole number from 1 to 200.");
    }

    @Test
    void cursorThatNoListGaveIsRefused() {
        api.stored(source, NOON);
        api.stored(source, NOON.plusSeconds(1));
        String given = api.listed("?limit=1").get("nextCursor").asString();
        String heldSomethingElse =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                "2026-03-01T12:00:00Z,orders".getBytes(StandardCharsets.UTF_8));

        for (String cursor :
                List.of(
                        "",
                        "abc",
                        "1",
                        "null",
                        UNKNOWN_ID,
                        "2026-03-01T12:00:00Z",
                        heldSomethingElse,
                        given.substring(0, given.length() - 6),
                        given + "!",
                        "%20" + given)) {
            assertRefused(
                    api.list("?cursor=" + cursor),
                    "cursor",
                    "The value of cursor must be the nextCursor of the page before.");
        }
        assertThat(api.ids("?cursor=" + given)).hasSize(1);
    }

    /** Whether the URL takes a parameter comes before what the parameter says. */
    @Test
    void parameterThatTheListDoesNotTakeIsRefusedBeforeAValueThatIsWrong() {
        assertRefused(api.list("?limit=0&source=orders&page=1"), "page", PARAMETER_NOT_TAKEN);
    }

    // The real server

    /**
     * A server reads a plus sign in a query string as a space. The requests of the tests above do
     * not go through one, so these do.
     */
    @Test
    void timeWithAPlusSignThatWasNotEncodedIsReadAsItWasMeant() throws Exception {
        String key = TestAdmin.createKey(mvc, session);
        UUID atNoon = api.stored(source, NOON);
        api.stored(source, NOON.minusSeconds(1));

        HttpResponse<String> plain = send(key, "?from=2026-03-01T13:00:00+01:00");
        HttpResponse<String> encoded = send(key, "?from=2026-03-01T13:00:00%2B01:00");

        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(json.readTree(plain.body()).get("items"))
                .extracting(item -> item.get("id").asString())
                .containsExactly(atNoon.toString());
        assertThat(encoded.body()).isEqualTo(plain.body());
    }

    @Test
    void realServerReadsTheParametersAsTheTestsDo() throws Exception {
        String key = TestAdmin.createKey(mvc, session);
        UUID id =
                api.stored(
                        source,
                        "evt 1+1",
                        List.of(new Header("X-Tag", "a&b=c")),
                        NOON.plusSeconds(1));
        api.stored(source, NOON);

        assertThat(send(key, "?q=evt%201%2B1").body()).contains(id.toString());
        assertThat(send(key, "?q=evt+1%2B1").body())
                .as("a plus sign is a space")
                .contains(id.toString());
        assertThat(send(key, "?q=a%26b%3Dc&limit=1").body()).contains(id.toString());
        assertThat(json.readTree(send(key, "?limit=1").body()).get("items")).hasSize(1);
        HttpResponse<String> twice = send(key, "?limit=1&limit=2");
        assertThat(twice.statusCode()).isEqualTo(400);
        assertThat(twice.body()).contains("The request can have limit once.");
        HttpResponse<String> unknown = send(key, "?page=2");
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(
                        json.readTree(unknown.body())
                                .get("error")
                                .get("details")
                                .get("field")
                                .asString())
                .isEqualTo("page");
        HttpResponse<String> empty = send(key, "?q=");
        assertThat(empty.statusCode()).isEqualTo(400);
        assertThat(empty.body()).contains("The value of q cannot be empty.");
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatSomeoneSearchesForIsNotLogged(CapturedOutput output) {
        api.stored(source, "evt_in_the_log", List.of(), NOON);

        assertThat(api.ids("?q=evt_in_the_log")).hasSize(1);
        assertThat(api.ids("?q=nothing_has_this_one")).isEmpty();
        assertThat(api.list("?q=refused_one&limit=0")).hasStatus(HttpStatus.BAD_REQUEST);

        assertThat(output)
                .doesNotContain("evt_in_the_log")
                .doesNotContain("nothing_has_this_one")
                .doesNotContain("refused_one");
    }

    // Helpers

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private HttpResponse<String> send(String key, String query) throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(
                    HttpRequest.newBuilder(
                                    URI.create("http://127.0.0.1:" + port + "/api/events" + query))
                            .header("Authorization", "Bearer " + key)
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
