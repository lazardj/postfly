package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.StubDestination.status;
import static org.postfly.delivery.RedeliveryApi.FIELDS_OF_A_DELIVERY;
import static org.postfly.delivery.RedeliveryApi.NOTHING_AT_THIS_URL;
import static org.postfly.delivery.RedeliveryApi.NO_SUCH_DELIVERY;
import static org.postfly.delivery.RedeliveryApi.UNKNOWN_ID;

import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.destinations.Destination;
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

/**
 * The retry of one failed delivery over HTTP: the delivery that it stores, what it leaves alone,
 * that it happens once, what it refuses and who may ask for it. These tests commit their rows and
 * clean up afterwards.
 */
@IntegrationTest
class RetryEndpointTests {

    private static final String NOT_FAILED =
            "Only a failed delivery can be retried. To send an event again that did not fail,"
                    + " replay the event.";
    private static final String ALREADY_REPEATED =
            "This delivery was sent again already. If the delivery that repeats it failed too,"
                    + " retry that one.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    @Autowired private AttemptRunner runner;

    @Autowired private ConnectionRepository connections;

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

    // What a retry stores

    @Test
    void retryStoresANewDeliveryOfTheSameEventThroughTheSameConnection() {
        Connection connection = data.connection(source, destination("a"));
        data.connection(source, destination("b"));
        Event event = data.event(source);
        UUID failed = api.failed(event.getId(), connection);

        MvcTestResult result = api.retry(failed);

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode retry = bodyOf(result);
        assertThat(retry.propertyNames()).containsExactly(FIELDS_OF_A_DELIVERY);
        assertThat(retry.get("id").asString()).isNotEqualTo(failed.toString());
        assertThat(retry.get("connectionId").asString()).isEqualTo(connection.getId().toString());
        assertThat(retry.get("destinationId").asString())
                .isEqualTo(connection.getDestination().getId().toString());
        assertThat(retry.get("state").asString()).isEqualTo("PENDING");
        assertThat(retry.get("origin").asString()).isEqualTo("manual_retry");
        assertThat(retry.get("replayOf").asString()).isEqualTo(failed.toString());
        assertThat(retry.get("attemptCount").intValue()).isZero();
        assertThat(retry.get("nextAttemptAt").asString())
                .isEqualTo(retry.get("createdAt").asString());
        assertThat(retry.get("lastStatus").isNull()).isTrue();
        assertThat(retry.get("lastError").isNull()).isTrue();
        assertThat(retry.get("updatedAt").asString()).isEqualTo(retry.get("createdAt").asString());
        assertThat(retry.get("attempts").isArray()).isTrue();
        assertThat(retry.get("attempts")).isEmpty();
        assertThat(api.deliveriesOf(event.getId())).containsExactly(failed, idOf(retry));
        assertThat(api.deliveries()).isEqualTo(2);
    }

    @Test
    void retryIsStoredAsADeliveryThatIsDueAtOnce() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        UUID failed = api.failed(event.getId(), connection);

        JsonNode retry = api.retried(failed);

        Map<String, Object> row = api.row(idOf(retry));
        assertThat(row.get("event_id")).isEqualTo(event.getId());
        assertThat(row.get("connection_id")).isEqualTo(connection.getId());
        assertThat(row.get("destination_id")).isEqualTo(connection.getDestination().getId());
        assertThat(row.get("state")).isEqualTo("PENDING");
        assertThat(row.get("origin")).isEqualTo("manual_retry");
        assertThat(row.get("replay_of")).isEqualTo(failed);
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
    }

    /** The retry is shown with the event, after the delivery that it repeats. */
    @Test
    void retryIsAnsweredAsTheEventShowsIt() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        UUID failed = api.failed(event.getId(), connection);

        JsonNode retry = api.retried(failed);

        JsonNode shown =
                bodyOf(mvc.get().uri("/api/events/" + event.getId()).cookie(session).exchange())
                        .get("deliveries");
        assertThat(shown).hasSize(2);
        assertThat(shown.get(0).get("id").asString()).isEqualTo(failed.toString());
        assertThat(shown.get(0).get("state").asString()).isEqualTo("FAILED");
        assertThat(shown.get(0).get("attempts")).hasSize(3);
        assertThat(shown.get(1)).isEqualTo(retry);
    }

    @Test
    void retryLeavesTheFailedDeliveryAndEveryAttemptAsTheyWere() {
        Connection connection = data.connection(source, destination("a"));
        Connection another = data.connection(source, destination("b"));
        Event event = data.event(source);
        UUID failed = api.failed(event.getId(), connection);
        api.failed(event.getId(), another);
        api.failed(data.event(source).getId(), connection);
        api.delivery(event.getId(), another, "RETRYING");
        List<Map<String, Object>> before = api.history();
        long attempts = api.attempts();

        JsonNode retry = api.retried(failed);

        List<Map<String, Object>> after = api.history();
        assertThat(after).as("nothing was changed or taken away").containsAll(before);
        assertThat(after).as("one delivery more, and nothing else").hasSize(before.size() + 1);
        assertThat(api.attempts()).as("a retry stores no attempt").isEqualTo(attempts);
        assertThat(api.row(failed).get("state")).isEqualTo("FAILED");
        assertThat(api.row(failed).get("attempt_count")).isEqualTo(3);
        assertThat(api.repeatsOf(failed)).containsExactly(idOf(retry));
    }

    /**
     * A retry does not route the event again: it repeats a delivery that was routed. So what the
     * connection is like by now does not stand in its way.
     */
    @Test
    void retryGoesAheadWhateverTheConnectionIsLikeByNow() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        UUID failed = api.failed(event.getId(), connection);
        connection.setEnabled(false);
        connection.setFilterRules(
                data.json("[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"other\"}]"));
        connections.saveAndFlush(connection);
        jdbc.sql("UPDATE destinations SET paused = true").update();
        jdbc.sql("UPDATE sources SET enabled = false").update();

        JsonNode retry = api.retried(failed);

        assertThat(retry.get("state").asString()).isEqualTo("PENDING");
        assertThat(api.row(idOf(retry)).get("state")).isEqualTo("PENDING");
    }

    // The attempts of a retry

    @Test
    void retryHasEveryAttemptOfThePolicyToGoAndTheFailedDeliveryKeepsItsOwn() {
        Connection connection = data.connection(source, data.destination(stub.url("/hooks")));
        connection.setRetryPolicy(data.json("{\"maxAttempts\": 1}"));
        connections.saveAndFlush(connection);
        Event event = data.event(source);
        UUID original = data.delivery(event, connection).getId();
        stub.answer(status(500), status(200));
        runner.run(data.claim(original));
        assertThat(api.row(original).get("state")).as("out of attempts").isEqualTo("FAILED");
        Map<String, Object> failed = api.row(original);

        UUID retry = idOf(api.retried(original));
        assertThat(stub.requests()).as("a retry sends nothing by itself").hasSize(1);
        runner.run(data.claim(retry));

        assertThat(stub.requests()).hasSize(2);
        StubDestination.Request first = stub.requests().get(0);
        StubDestination.Request second = stub.requests().get(1);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(second.header("Postfly-Event-Id")).isEqualTo(event.getId().toString());
        assertThat(second.header("Postfly-Delivery-Id")).isEqualTo(retry.toString());
        assertThat(first.header("Postfly-Delivery-Id")).isEqualTo(original.toString());
        assertThat(second.header("Postfly-Attempt")).as("it counts from one").isEqualTo("1");
        assertThat(second.header("Idempotency-Key"))
                .isEqualTo(event.getId() + ":" + connection.getId())
                .isEqualTo(first.header("Idempotency-Key"));
        assertThat(api.row(retry).get("state")).isEqualTo("SUCCEEDED");
        assertThat(api.row(retry).get("attempt_count")).isEqualTo(1);
        assertThat(api.row(original)).as("the failed one is as it was").isEqualTo(failed);
        assertThat(attemptsOf(original)).containsExactly("1:500");
        assertThat(attemptsOf(retry)).containsExactly("1:200");
    }

    // A delivery that did not fail

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FILTERED"})
    void deliveryThatDidNotFailIsNotRetried(String state) {
        Connection connection = data.connection(source, destination("a"));
        UUID id = api.delivery(data.event(source).getId(), connection, state);
        Map<String, Object> before = api.row(id);

        MvcTestResult result = api.retry(id);

        assertThat(result)
                .hasStatus(HttpStatus.CONFLICT)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(result))
                .isEqualTo(
                        json.readTree(
                                """
                                {"error": {"code": "delivery_not_failed", "message": "%s",
                                 "details": {"state": "%s"}}}
                                """
                                        .formatted(NOT_FAILED, state)));
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    // Once

    @Test
    void deliveryIsRetriedOnce() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);
        JsonNode retry = api.retried(failed);

        MvcTestResult again = api.retry(failed);

        assertThat(again)
                .hasStatus(HttpStatus.CONFLICT)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(again))
                .isEqualTo(
                        json.readTree(
                                """
                                {"error": {"code": "delivery_already_repeated", "message": "%s",
                                 "details": {"repeatedBy": "%s"}}}
                                """
                                        .formatted(ALREADY_REPEATED, retry.get("id").asString())));
        assertThat(api.deliveries()).as("nothing more is stored").isEqualTo(2);
        assertThat(api.repeatsOf(failed)).containsExactly(idOf(retry));
    }

    /** What is retried next is the retry, once it has failed too. */
    @Test
    void retryThatFailedTooIsTheOneToRetry() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);
        UUID retry = idOf(api.retried(failed));
        assertThat(api.retry(retry))
                .as("the retry has not failed yet")
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("delivery_not_failed");
        jdbc.sql("UPDATE deliveries SET state = 'FAILED', next_attempt_at = NULL WHERE id = ?")
                .param(retry)
                .update();

        JsonNode second = api.retried(retry);

        assertThat(second.get("origin").asString()).isEqualTo("manual_retry");
        assertThat(second.get("replayOf").asString()).isEqualTo(retry.toString());
        assertThat(api.retry(failed))
                .as("the first one stays repeated")
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .extractingPath("$.error.details.repeatedBy")
                .isEqualTo(retry.toString());
        assertThat(api.deliveries()).isEqualTo(3);
    }

    @Test
    void deliveryThatAReplayRepeatsIsNotRetried() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        UUID failed = api.failed(event.getId(), connection);
        String replay = api.replayed(event.getId(), null).getFirst().get("id").asString();

        MvcTestResult result = api.retry(failed);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        JsonNode error = bodyOf(result).get("error");
        assertThat(error.get("code").asString()).isEqualTo("delivery_already_repeated");
        assertThat(error.get("message").asString()).isEqualTo(ALREADY_REPEATED);
        assertThat(error.get("details").get("repeatedBy").asString()).isEqualTo(replay);
        assertThat(api.deliveries()).isEqualTo(2);
    }

    /** Two replays at the same moment can both repeat one delivery. The answer names the latest. */
    @Test
    void refusalNamesTheLatestDeliveryThatRepeatsTheFailedOne() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);
        UUID another = api.failed(data.event(source).getId(), connection);
        UUID first = api.repeatOf(failed, "replay", "SUCCEEDED");
        UUID second = api.repeatOf(failed, "replay", "FAILED");
        api.repeatOf(another, "replay", "PENDING");
        // The table no longer has the deliveries in the order of their ids.
        data.storeDeliveriesAgainNewestFirst(List.of(first, second));
        jdbc.sql("UPDATE deliveries SET replay_of = ? WHERE id IN (?, ?)")
                .params(failed, first, second)
                .update();

        MvcTestResult result = api.retry(failed);

        assertThat(result)
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .extractingPath("$.error.details.repeatedBy")
                .isEqualTo(second.toString());
        assertThat(api.retried(second).get("replayOf").asString())
                .as("the latest one failed, and can be retried")
                .isEqualTo(second.toString());
    }

    /** Someone who presses twice, or two people at once, have the delivery sent once. */
    @Test
    void retriesOfOneDeliveryAtTheSameMomentStoreOneDelivery() throws Exception {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);
        int requests = 8;
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MvcTestResult>> answers = new ArrayList<>();
        try (ExecutorService others = Executors.newFixedThreadPool(requests)) {
            for (int i = 0; i < requests; i++) {
                Callable<MvcTestResult> retry =
                        () -> {
                            go.await();
                            return api.retry(failed);
                        };
                answers.add(others.submit(retry));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            List<String> named = new ArrayList<>();
            for (Future<MvcTestResult> answer : answers) {
                MvcTestResult result = answer.get(30, TimeUnit.SECONDS);
                statuses.add(result.getResponse().getStatus());
                if (result.getResponse().getStatus() == 409) {
                    named.add(
                            bodyOf(result)
                                    .get("error")
                                    .get("details")
                                    .get("repeatedBy")
                                    .asString());
                }
            }

            List<UUID> stored = api.repeatsOf(failed);
            assertThat(stored).as("one retry is stored").hasSize(1);
            assertThat(statuses).containsOnly(200, 409);
            assertThat(statuses.stream().filter(status -> status == 200)).hasSize(1);
            assertThat(named)
                    .as("every other request is told which delivery repeats it")
                    .hasSize(requests - 1)
                    .containsOnly(stored.getFirst().toString());
        }
    }

    // A request with a body

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"{}", "null", " {\n} "})
    void retryTakesARequestWithoutFields(String body) {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        assertThat(api.retry(failed, body)).hasStatus(HttpStatus.OK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"force\": true}", "{\"connectionIds\": []}", "[]", "\"again\"", "5"})
    void retryRefusesARequestThatSendsSomething(String body) {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        MvcTestResult result = api.retry(failed, body);

        assertRefused(result, null, "This URL takes no fields.");
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    // A delivery that is not there

    @Test
    void retryOfADeliveryThatIsNotThereIs404() {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        api.failed(event.getId(), connection);

        assertNotFound(api.retry(UNKNOWN_ID), NO_SUCH_DELIVERY);
        assertNotFound(api.retry(event.getId()), NO_SUCH_DELIVERY);
        assertNotFound(api.retry(connection.getId()), NO_SUCH_DELIVERY);
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "1", "0193a6b2-7c1e-7000-8000", "null", "bulk-retry"})
    void urlWithSomethingThatIsNoIdIs404(String id) {
        assertNotFound(api.retry(id), NOTHING_AT_THIS_URL);
    }

    @Test
    void idInTheUrlIsTakenInCapitalsToo() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        JsonNode retry = api.retried(failed.toString().toUpperCase(Locale.ROOT));

        assertThat(retry.get("replayOf").asString()).isEqualTo(failed.toString());
    }

    @Test
    void deliveryItselfHasNoUrlToReadItAt() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        assertNotFound(
                mvc.get().uri("/api/deliveries/" + failed).cookie(session).exchange(),
                NOTHING_AT_THIS_URL);
        assertNotFound(
                mvc.get().uri("/api/deliveries").cookie(session).exchange(), NOTHING_AT_THIS_URL);
    }

    // Who may

    @Test
    void apiKeyCanRetryAndNeedsNoCsrfToken() {
        String key = TestAdmin.createKey(mvc, session);
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/deliveries/" + failed + "/retry")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(api.repeatsOf(failed)).hasSize(1);
    }

    @Test
    void nobodyRetriesWithoutSigningInOrAKey() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                TestAdmin.withCsrfToken(mvc.post().uri("/api/deliveries/" + failed + "/retry"))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result)).doesNotContain(failed.toString());
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @Test
    void keyThatWasRevokedRetriesNothing() {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/deliveries/" + failed + "/retry")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @Test
    void retryBySomeoneSignedInNeedsTheCsrfToken() {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                mvc.post().uri("/api/deliveries/" + failed + "/retry").cookie(session).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "PATCH", "DELETE"})
    void urlOfARetryTakesPostOnly(String method) {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method))
                                        .uri("/api/deliveries/" + failed + "/retry"),
                                session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysWhichDeliveryWasRetriedAsWhich(CapturedOutput output) {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = api.failed(data.event(source).getId(), connection);

        JsonNode retry = api.retried(failed);
        api.retry(failed);

        assertThat(output.getOut())
                .containsOnlyOnce(
                        "Delivery "
                                + failed
                                + " was retried as delivery "
                                + retry.get("id").asString())
                .doesNotContain(".test/hooks");
    }

    // Helpers

    private Destination destination(String name) {
        return data.destination("https://" + name + ".test/hooks");
    }

    /** The attempts of a delivery, each as its number and the status that it got. */
    private List<String> attemptsOf(UUID deliveryId) {
        return jdbc.sql(
                        """
                        SELECT attempt_number || ':' || status_code FROM delivery_attempts
                        WHERE delivery_id = ? ORDER BY attempt_number
                        """)
                .param(deliveryId)
                .query(String.class)
                .list();
    }

    private static UUID idOf(JsonNode delivery) {
        return UUID.fromString(delivery.get("id").asString());
    }
}
