package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.delivery.RedeliveryApi.NOTHING_AT_THIS_URL;
import static org.postfly.delivery.RedeliveryApi.UNKNOWN_ID;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.ZoneOffset;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * The retry of every failed delivery to a destination over HTTP: which deliveries it retries, that
 * it retries each one once, what it refuses and who may ask for it. These tests commit their rows
 * and clean up afterwards.
 */
@IntegrationTest
class BulkRetryEndpointTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");

    private static final String NO_DESTINATION =
            "A bulk retry needs a destination. Send its id as destinationId.";
    private static final String NO_TIME =
            "The value of %s must be a time with its time zone, such as 2026-01-31T12:00:00Z.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private Cookie session;
    private RedeliveryApi api;
    private Source source;
    private Destination destination;
    private Connection connection;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new RedeliveryApi(mvc, session, jdbc);
        source = data.source("orders");
        destination = data.destination("https://billing.test/hooks");
        connection = data.connection(source, destination);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // Which deliveries

    @Test
    void bulkRetryRetriesEveryFailedDeliveryToTheDestination() {
        Connection second = data.connection(data.source("invoices"), destination);
        Connection elsewhere = data.connection(source, data.destination("https://crm.test/hooks"));
        Event event = data.event(source);
        Event another = data.event(source);
        UUID first = api.failed(event.getId(), connection);
        UUID throughTheSecond = api.failed(another.getId(), second);
        UUID toAnotherDestination = api.failed(event.getId(), elsewhere);
        List<UUID> notFailed = new ArrayList<>();
        for (String state : List.of("PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FILTERED")) {
            notFailed.add(api.delivery(data.event(source).getId(), connection, state));
        }

        MvcTestResult result = api.bulkRetry(of(destination));

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(result)).isEqualTo(json.readTree("{\"retried\": 2}"));
        assertThat(api.deliveries()).isEqualTo(3 + 5 + 2);
        assertThat(api.repeatsOf(first)).hasSize(1);
        assertThat(api.repeatsOf(throughTheSecond)).hasSize(1);
        assertThat(api.repeatsOf(toAnotherDestination)).isEmpty();
        assertThat(notFailed).allSatisfy(id -> assertThat(api.repeatsOf(id)).isEmpty());
        Map<String, Object> retry = api.row(api.repeatsOf(throughTheSecond).getFirst());
        assertThat(retry.get("event_id")).isEqualTo(another.getId());
        assertThat(retry.get("connection_id")).isEqualTo(second.getId());
        assertThat(retry.get("destination_id")).isEqualTo(destination.getId());
        assertThat(retry.get("state")).isEqualTo("PENDING");
        assertThat(retry.get("origin")).isEqualTo("manual_retry");
        assertThat(retry.get("attempt_count")).isEqualTo(0);
        assertThat(retry.get("next_attempt_at")).isEqualTo(retry.get("created_at"));
        assertThat(retry.get("locked_until")).isNull();
        assertThat(retry.get("last_status")).isNull();
        assertThat(retry.get("last_error")).isNull();
        assertThat(data.claim(api.repeatsOf(first).getFirst()).getAttemptCount())
                .as("a worker takes a retry as its first attempt")
                .isEqualTo(1);
    }

    @Test
    void bulkRetryLeavesEveryDeliveryAndEveryAttemptThatThereWasAsItWas() {
        Event event = data.event(source);
        api.failed(event.getId(), connection);
        api.failed(data.event(source).getId(), connection);
        api.delivery(event.getId(), connection, "RETRYING");
        List<Map<String, Object>> before = api.history();
        long attempts = api.attempts();

        assertThat(api.bulkRetried(of(destination))).isEqualTo(2);

        List<Map<String, Object>> after = api.history();
        assertThat(after).as("nothing was changed or taken away").containsAll(before);
        assertThat(after).as("two deliveries more, and nothing else").hasSize(before.size() + 2);
        assertThat(api.attempts()).as("a retry stores no attempt").isEqualTo(attempts);
    }

    @Test
    void bulkRetryOfADestinationWithNothingFailedRetriesNothing() {
        api.delivery(data.event(source).getId(), connection, "SUCCEEDED");
        Destination unused = data.destination("https://unused.test/hooks");

        assertThat(api.bulkRetried(of(destination))).isZero();
        assertThat(api.bulkRetried(of(unused))).isZero();
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @Test
    void idOfTheDestinationIsTakenInCapitalsToo() {
        api.failed(data.event(source).getId(), connection);

        assertThat(
                        api.bulkRetried(
                                "{\"destinationId\": \"%s\"}"
                                        .formatted(
                                                destination
                                                        .getId()
                                                        .toString()
                                                        .toUpperCase(Locale.ROOT))))
                .isEqualTo(1);
    }

    // Once

    /** Asking again, after a click too many or an answer that got lost, sends nothing twice. */
    @Test
    void secondBulkRetryRetriesNothingAgain() {
        UUID first = api.failed(data.event(source).getId(), connection);
        UUID second = api.failed(data.event(source).getId(), connection);

        assertThat(api.bulkRetried(of(destination))).isEqualTo(2);
        assertThat(api.bulkRetried(of(destination))).isZero();

        assertThat(api.repeatsOf(first)).hasSize(1);
        assertThat(api.repeatsOf(second)).hasSize(1);
        assertThat(api.deliveries()).isEqualTo(4);
    }

    @Test
    void bulkRetryLeavesOutWhatIsRepeatedAlreadyAndTakesTheRetriesThatFailedToo() {
        Event event = data.event(source);
        UUID retriedByHand = api.failed(event.getId(), connection);
        UUID retry = UUID.fromString(api.retried(retriedByHand).get("id").asString());
        UUID replayed = api.failed(data.event(source).getId(), connection);
        api.repeatOf(replayed, "replay", "SUCCEEDED");
        UUID retriedAndFailedAgain = api.failed(data.event(source).getId(), connection);
        UUID failedAgain = api.repeatOf(retriedAndFailedAgain, "manual_retry", "FAILED");
        UUID replayedAndFailedAgain = api.failed(data.event(source).getId(), connection);
        UUID failedReplay = api.repeatOf(replayedAndFailedAgain, "replay", "FAILED");
        UUID untouched = api.failed(data.event(source).getId(), connection);

        assertThat(api.bulkRetried(of(destination))).isEqualTo(3);

        assertThat(api.repeatsOf(retriedByHand)).containsExactly(retry);
        assertThat(api.repeatsOf(retry)).as("the retry is still pending").isEmpty();
        assertThat(api.repeatsOf(replayed)).hasSize(1);
        assertThat(api.repeatsOf(retriedAndFailedAgain)).containsExactly(failedAgain);
        assertThat(api.repeatsOf(replayedAndFailedAgain)).containsExactly(failedReplay);
        assertThat(api.repeatsOf(failedAgain)).hasSize(1);
        assertThat(api.repeatsOf(failedReplay)).hasSize(1);
        assertThat(api.repeatsOf(untouched)).hasSize(1);
        assertThat(api.row(api.repeatsOf(failedReplay).getFirst()).get("origin"))
                .isEqualTo("manual_retry");
    }

    @Test
    void retriesAreStoredInTheOrderOfTheDeliveriesThatTheyRepeat() {
        List<UUID> failed = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            failed.add(api.failed(data.event(source).getId(), connection, NOON.plusSeconds(i)));
        }
        // Neither the table nor the index of the failed deliveries has them in the order of
        // their ids any more: the table has the newest first, and so has the index.
        data.storeDeliveriesAgainNewestFirst(failed);

        assertThat(api.bulkRetried(of(destination))).isEqualTo(12);

        List<UUID> repeated =
                jdbc.sql("SELECT replay_of FROM deliveries WHERE replay_of IS NOT NULL ORDER BY id")
                        .query(UUID.class)
                        .list();
        assertThat(repeated).containsExactlyElementsOf(failed);
    }

    @Test
    void bulkRetriesAtTheSameMomentRetryEachDeliveryOnce() throws Exception {
        List<UUID> failed = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            failed.add(api.failed(data.event(source).getId(), connection));
        }
        int requests = 6;
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> answers = new ArrayList<>();
        try (ExecutorService others = Executors.newFixedThreadPool(requests + 2)) {
            for (int i = 0; i < requests; i++) {
                Callable<Integer> bulkRetry =
                        () -> {
                            go.await();
                            return api.bulkRetried(of(destination));
                        };
                answers.add(others.submit(bulkRetry));
            }
            // One by one at the same moment too.
            Future<Integer> first = others.submit(() -> statusOfRetryWhen(go, failed.get(0)));
            Future<Integer> last = others.submit(() -> statusOfRetryWhen(go, failed.get(39)));
            go.countDown();
            int retriedInBulk = 0;
            for (Future<Integer> answer : answers) {
                retriedInBulk += answer.get(30, TimeUnit.SECONDS);
            }
            int retriedOneByOne = 0;
            for (Future<Integer> one : List.of(first, last)) {
                int status = one.get(30, TimeUnit.SECONDS);
                assertThat(status).isIn(200, 409);
                retriedOneByOne += status == 200 ? 1 : 0;
            }

            assertThat(retriedInBulk + retriedOneByOne)
                    .as("what the answers say was retried")
                    .isEqualTo(40);
            assertThat(failed).allSatisfy(id -> assertThat(api.repeatsOf(id)).hasSize(1));
            assertThat(api.deliveries()).isEqualTo(80);
        }
    }

    // The time range

    @Test
    void bulkRetryCanBeLimitedToTheDeliveriesThatFailedInATimeRange() {
        UUID before = api.failed(data.event(source).getId(), connection, NOON.minusNanos(1000));
        UUID atTheStart = api.failed(data.event(source).getId(), connection, NOON);
        UUID within = api.failed(data.event(source).getId(), connection, NOON.plusSeconds(1800));
        UUID atTheEnd = api.failed(data.event(source).getId(), connection, NOON.plusSeconds(3600));

        int retried =
                api.bulkRetried(
                        """
                        {"destinationId": "%s", "from": "2026-03-01T12:00:00Z",
                         "to": "2026-03-01T14:00:00+01:00"}
                        """
                                .formatted(destination.getId()));

        assertThat(retried).isEqualTo(2);
        assertThat(api.repeatsOf(before)).as("failed before the range").isEmpty();
        assertThat(api.repeatsOf(atTheStart)).as("the start is in the range").hasSize(1);
        assertThat(api.repeatsOf(within)).hasSize(1);
        assertThat(api.repeatsOf(atTheEnd)).as("the end is not in the range").isEmpty();
    }

    /** The range is about when a delivery failed, not about when its event arrived. */
    @Test
    void timeRangeGoesByWhenADeliveryFailed() {
        UUID failedInTheRange = api.failed(data.event(source).getId(), connection, NOON);
        jdbc.sql("UPDATE deliveries SET created_at = ? WHERE id = ?")
                .params(NOON.minusSeconds(86400).atOffset(ZoneOffset.UTC), failedInTheRange)
                .update();
        jdbc.sql("UPDATE events SET received_at = ?")
                .param(NOON.minusSeconds(86400).atOffset(ZoneOffset.UTC))
                .update();

        int retried =
                api.bulkRetried(
                        "{\"destinationId\": \"%s\", \"from\": \"%s\", \"to\": \"%s\"}"
                                .formatted(
                                        destination.getId(),
                                        NOON.minusSeconds(60),
                                        NOON.plusSeconds(60)));

        assertThat(retried).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "\"from\": \"2026-03-01T12:00:00Z\"                                       | 2",
                "\"to\": \"2026-03-01T12:00:00Z\"                                         | 1",
                "\"from\": null, \"to\": null                                             | 3",
                "\"from\": \"2026-03-01T11:00:00Z\", \"to\": null                         | 3",
                "\"from\": \"2026-03-01T12:30:00.000001Z\"                                | 0",
                "\"from\": \"2026-03-01T13:00:00Z\", \"to\": \"2026-03-01T12:00:00Z\"     | 0",
                "\"from\": \"2026-03-01T12:00:00Z\", \"to\": \"2026-03-01T12:00:00Z\"     | 0",
                "\"from\": \"2026-03-01T12:00:00Z\", \"to\": \"2026-03-01T12:00:00.001Z\" | 1",
                "\"from\": \"0001-01-01T00:00:00Z\", \"to\": \"9999-12-31T23:59:59Z\"     | 3",
            })
    void eitherEndOfTheTimeRangeCanBeLeftOpen(String range, int expected) {
        api.failed(data.event(source).getId(), connection, NOON.minusSeconds(1800));
        api.failed(data.event(source).getId(), connection, NOON);
        api.failed(data.event(source).getId(), connection, NOON.plusSeconds(1800));

        int retried =
                api.bulkRetried(
                        "{\"destinationId\": \"%s\", %s}".formatted(destination.getId(), range));

        assertThat(retried).isEqualTo(expected);
        assertThat(api.deliveries()).isEqualTo(3 + expected);
    }

    // What is refused

    @ParameterizedTest
    @ValueSource(
            strings = {"{}", "{\"destinationId\": null}", "{\"from\": \"2026-03-01T12:00:00Z\"}"})
    void bulkRetryNeedsADestination(String body) {
        api.failed(data.event(source).getId(), connection);

        assertRefused(api.bulkRetry(body), "destinationId", NO_DESTINATION);
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "5               | The value of destinationId must be text.",
                "true            | The value of destinationId must be text.",
                "[\"{id}\"]      | The value of destinationId must be text.",
                "{\"id\": 1}     | The value of destinationId must be text.",
                "\"\"            | There is no destination with this id.",
                "\"billing\"     | There is no destination with this id.",
                "\"{id} \"       | There is no destination with this id.",
                "\"{unknown}\"   | There is no destination with this id.",
                "\"{source}\"    | There is no destination with this id.",
                "\"{connection}\"| There is no destination with this id.",
            })
    void destinationThatCannotBeUsedIsRefused(String value, String message) {
        api.failed(data.event(source).getId(), connection);
        String filled =
                value.replace("{id}", destination.getId().toString())
                        .replace("{unknown}", UNKNOWN_ID)
                        .replace("{source}", source.getId().toString())
                        .replace("{connection}", connection.getId().toString());

        MvcTestResult result = api.bulkRetry("{\"destinationId\": " + filled + "}");

        assertRefused(result, "destinationId", message);
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "5",
                "1772366400",
                "true",
                "\"\"",
                "\"yesterday\"",
                "\"2026-03-01\"",
                "\"2026-03-01T12:00:00\"",
                "\"2026-03-01 12:00:00Z\"",
                "\"2026-03-01T12:00:00 01:00\"",
                "\" 2026-03-01T12:00:00Z\"",
                "\"2026-02-30T12:00:00Z\"",
                "\"0000-12-31T23:59:59Z\"",
                "\"+10000-01-01T00:00:00Z\"",
                "[\"2026-03-01T12:00:00Z\"]",
                "{\"at\": \"2026-03-01T12:00:00Z\"}"
            })
    void endOfTheTimeRangeThatIsNoTimeIsRefused(String value) {
        api.failed(data.event(source).getId(), connection);

        for (String field : List.of("from", "to")) {
            MvcTestResult result =
                    api.bulkRetry(
                            "{\"destinationId\": \"%s\", \"%s\": %s}"
                                    .formatted(destination.getId(), field, value));

            assertRefused(result, field, NO_TIME.formatted(field));
        }
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    /**
     * A request cannot ask for deliveries in another state: there is nothing to retry but what
     * failed.
     */
    @ParameterizedTest
    @ValueSource(strings = {"state", "connectionId", "destination", "sourceId", "limit"})
    void fieldThatABulkRetryDoesNotTakeIsRefused(String field) {
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                api.bulkRetry(
                        "{\"destinationId\": \"%s\", \"%s\": \"FAILED\"}"
                                .formatted(destination.getId(), field));

        assertRefused(
                result,
                field,
                "The request has a field that this URL does not take. It takes: destinationId,"
                        + " from, to.");
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "\"all\"", "5", "null", "{", ""})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result = api.bulkRetry(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(api.deliveries()).as("nothing is stored").isEqualTo(1);
    }

    @Test
    void requestWithoutABodyIsRefused() {
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result = api.bulkRetry(null);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    // Who may

    @Test
    void apiKeyCanRetryInBulkAndNeedsNoCsrfToken() {
        String key = TestAdmin.createKey(mvc, session);
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/deliveries/bulk-retry")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(of(destination))
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(bodyOf(result).get("retried").intValue()).isEqualTo(1);
    }

    @Test
    void nobodyRetriesInBulkWithoutSigningInOrAKey() {
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                TestAdmin.withCsrfToken(mvc.post().uri("/api/deliveries/bulk-retry"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(of(destination))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @Test
    void keyThatWasRevokedRetriesNothing() {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/deliveries/bulk-retry")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(of(destination))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @Test
    void bulkRetryBySomeoneSignedInNeedsTheCsrfToken() {
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                mvc.post()
                        .uri("/api/deliveries/bulk-retry")
                        .cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(of(destination))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "PATCH", "DELETE"})
    void urlOfABulkRetryTakesPostOnly(String method) {
        api.failed(data.event(source).getId(), connection);

        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method))
                                        .uri("/api/deliveries/bulk-retry"),
                                session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(of(destination))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.deliveries()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/deliveries/bulk-retry/", "/api/deliveries/bulk-retry/retry"})
    void urlBelowTheBulkRetryIs404(String uri) {
        assertNotFound(
                TestAdmin.signedIn(mvc.post().uri(uri), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(of(destination))
                        .exchange(),
                NOTHING_AT_THIS_URL);
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysHowManyDeliveriesToWhichDestinationWereRetried(CapturedOutput output) {
        api.failed(data.event(source).getId(), connection);
        api.failed(data.event(source).getId(), connection);

        api.bulkRetried(of(destination));

        assertThat(output.getOut())
                .contains(
                        "2 failed deliveries to destination "
                                + destination.getId()
                                + " were retried")
                .doesNotContain("billing.test");
    }

    // Helpers

    /** The body of a bulk retry of everything that failed at the destination. */
    private static String of(Destination destination) {
        return "{\"destinationId\": \"%s\"}".formatted(destination.getId());
    }

    private int statusOfRetryWhen(CountDownLatch go, UUID deliveryId) throws InterruptedException {
        go.await();
        return api.retry(deliveryId).getResponse().getStatus();
    }
}
