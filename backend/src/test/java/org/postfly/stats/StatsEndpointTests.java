package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.textOf;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/**
 * The stats over HTTP: what they count, that they count it anew every time, and who may read them.
 * These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class StatsEndpointTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");
    private static final String NO_PARAMETERS = "This URL takes no parameters.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    private Cookie session;
    private StatsApi api;
    private Source source;
    private Destination billing;
    private Connection toBilling;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new StatsApi(mvc, session, jdbc);
        source = data.source("orders");
        billing = data.destination("https://billing.test/hooks");
        toBilling = data.connection(source, billing);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // The answer

    @Test
    void instanceWithoutDeliveriesHasAnEmptyQueueAndNothingThatFailed() {
        MvcTestResult result = api.stats();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(textOf(result))
                .as("these fields and no others, in this order, with numbers as numbers")
                .isEqualTo(
                        "{\"queue\":{\"pending\":0,\"inFlight\":0,\"retrying\":0},"
                                + "\"failed\":{\"total\":0,\"byDestination\":[]}}");
    }

    @Test
    void answerWithDeliveriesHasTheseFieldsAndNoOthers() {
        UUID event = data.event(source).getId();
        api.delivery(event, toBilling, "PENDING");
        api.failed(event, toBilling, NOON);

        assertThat(textOf(api.stats()))
                .isEqualTo(
                        "{\"queue\":{\"pending\":1,\"inFlight\":0,\"retrying\":0},"
                                + "\"failed\":{\"total\":1,\"byDestination\":[{\"destinationId\":\""
                                + billing.getId()
                                + "\",\"count\":1,\"firstFailedAt\":\"2026-03-01T12:00:00Z\","
                                + "\"lastFailedAt\":\"2026-03-01T12:00:00Z\"}]}}");
    }

    // The queue

    @Test
    void queueCountsTheDeliveriesThatAreNotAtAnEndYetByTheirState() {
        store("PENDING", 3);
        store("IN_FLIGHT", 2);
        store("RETRYING", 4);
        store("SUCCEEDED", 5);
        store("FILTERED", 6);
        store("FAILED", 7);

        assertThat(api.queue()).as("pending, in flight, retrying").containsExactly(3L, 2L, 4L);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, 2, 0, 0", "IN_FLIGHT, 0, 2, 0", "RETRYING, 0, 0, 2"})
    void stateOfTheQueueThatNoDeliveryIsInCountsZero(
            String state, long pending, long inFlight, long retrying) {
        store(state, 2);

        assertThat(api.queue()).containsExactly(pending, inFlight, retrying);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCEEDED", "FAILED", "FILTERED"})
    void deliveryThatIsAtAnEndIsNotInTheQueue(String state) {
        store(state, 3);

        assertThat(api.queue()).containsExactly(0L, 0L, 0L);
    }

    @Test
    void queueCountsTheDeliveriesToEveryDestination() {
        Connection toCrm = data.connection(source, data.destination("https://crm.test/hooks"));
        UUID event = data.event(source).getId();
        api.delivery(event, toBilling, "PENDING");
        api.delivery(event, toCrm, "PENDING");
        api.delivery(event, toCrm, "RETRYING");

        assertThat(api.queue()).containsExactly(2L, 0L, 1L);
    }

    // What failed

    @Test
    void failedCountsTheDeliveriesThatFailedForEachDestination() {
        Destination crm = data.destination("https://crm.test/hooks");
        Connection toCrm = data.connection(source, crm);
        Connection alsoToCrm = data.connection(data.source("invoices"), crm);
        Connection toArchive =
                data.connection(source, data.destination("https://archive.test/hooks"));
        UUID event = data.event(source).getId();
        api.failed(event, toBilling);
        api.failed(event, toCrm);
        api.failed(event, alsoToCrm);
        api.failed(data.event(source).getId(), toCrm);
        api.delivery(event, toArchive, "SUCCEEDED");
        api.delivery(event, toArchive, "RETRYING");
        api.delivery(event, toBilling, "FILTERED");

        JsonNode failed = api.read().get("failed");

        assertThat(failed.get("total").longValue()).isEqualTo(4);
        assertThat(failed.get("byDestination"))
                .as("a destination where nothing failed is left out")
                .extracting(row -> row.get("destinationId").stringValue() + " x" + row.get("count"))
                .containsExactly(crm.getId() + " x3", billing.getId() + " x1");
    }

    /** The moments are those of the failures, not those at which the deliveries were created. */
    @Test
    void firstAndLastFailureAreTheMomentsAtWhichTheDeliveriesFailed() {
        UUID event = data.event(source).getId();
        api.failed(event, toBilling, NOON);
        api.failed(event, toBilling, NOON.plusSeconds(1800));
        api.failed(event, toBilling, NOON.minusSeconds(7200).plusNanos(123_456_000));
        api.failed(event, toBilling, NOON.minusSeconds(600));

        JsonNode row = api.failedByDestination().getFirst();

        assertThat(row.get("count").longValue()).isEqualTo(4);
        assertThat(row.get("firstFailedAt").stringValue()).isEqualTo("2026-03-01T10:00:00.123456Z");
        assertThat(row.get("lastFailedAt").stringValue()).isEqualTo("2026-03-01T12:30:00Z");
    }

    @Test
    void momentsOfOneDestinationAreNotThoseOfAnother() {
        Destination crm = data.destination("https://crm.test/hooks");
        Connection toCrm = data.connection(source, crm);
        UUID event = data.event(source).getId();
        api.failed(event, toBilling, NOON);
        api.failed(event, toCrm, NOON.minusSeconds(3600));
        api.failed(event, toCrm, NOON.plusSeconds(3600));
        api.failed(event, toCrm, NOON.plusSeconds(60));

        assertThat(api.failedByDestination())
                .extracting(row ->
                        row.get("firstFailedAt").stringValue()
                                + " to "
                                + row.get("lastFailedAt").stringValue())
                .containsExactly(
                        "2026-03-01T11:00:00Z to 2026-03-01T13:00:00Z",
                        "2026-03-01T12:00:00Z to 2026-03-01T12:00:00Z");
    }

    /**
     * A failed delivery counts until it is sent again. What repeats it has a state of its own: it
     * is in the queue, or it succeeded, or it failed too and is then the one that counts.
     */
    @Test
    void failedDeliveryThatWasSentAgainCountsNoMore() {
        UUID event = data.event(source).getId();
        api.failed(event, toBilling);
        UUID retried = api.failed(event, toBilling);
        UUID replayed = api.failed(event, toBilling);
        UUID retriedInVain = api.failed(event, toBilling);
        api.repeatOf(retried, "manual_retry", "PENDING");
        api.repeatOf(replayed, "replay", "SUCCEEDED");
        api.repeatOf(retriedInVain, "manual_retry", "FAILED");

        JsonNode stats = api.read();

        assertThat(stats.get("failed").get("total").longValue())
                .as("the one that nothing repeats, and the retry that failed too")
                .isEqualTo(2);
        assertThat(stats.get("failed").get("byDestination").get(0).get("count").longValue())
                .isEqualTo(2);
        assertThat(stats.get("queue").get("pending").longValue()).isEqualTo(1);
    }

    @Test
    void destinationWhoseFailedDeliveriesWereAllSentAgainIsLeftOut() {
        UUID event = data.event(source).getId();
        api.repeatOf(api.failed(event, toBilling), "replay", "SUCCEEDED");
        api.repeatOf(api.failed(event, toBilling), "manual_retry", "SUCCEEDED");

        JsonNode failed = api.read().get("failed");

        assertThat(failed.get("total").longValue()).isZero();
        assertThat(failed.get("byDestination")).isEmpty();
    }

    @Test
    void destinationWithTheMostFailuresComesFirstAndOfTwoWithAsManyTheOlderOne() {
        Destination second = data.destination("https://b.test/hooks");
        Destination third = data.destination("https://c.test/hooks");
        Destination fourth = data.destination("https://d.test/hooks");
        Connection toSecond = data.connection(source, second);
        Connection toThird = data.connection(source, third);
        Connection toFourth = data.connection(source, fourth);
        UUID event = data.event(source).getId();
        // The newest destination fails first, so that the order is not the one of the table.
        api.failed(event, toFourth);
        api.failed(event, toThird);
        api.failed(event, toThird);
        api.failed(event, toSecond);
        api.failed(event, toBilling);

        assertThat(api.failedByDestination())
                .extracting(row -> row.get("destinationId").stringValue())
                .containsExactly(
                        third.getId().toString(),
                        billing.getId().toString(),
                        second.getId().toString(),
                        fourth.getId().toString());
    }

    /** The stats and the bulk retry go by one rule for what failed and was not sent again. */
    @Test
    void bulkRetryRetriesAsManyDeliveriesAsTheStatsCountForTheDestination() {
        Destination crm = data.destination("https://crm.test/hooks");
        Connection toCrm = data.connection(source, crm);
        UUID event = data.event(source).getId();
        api.failed(event, toBilling);
        api.failed(event, toBilling);
        api.repeatOf(api.failed(event, toBilling), "replay", "FAILED");
        api.repeatOf(api.failed(event, toBilling), "manual_retry", "SUCCEEDED");
        api.failed(event, toCrm);
        JsonNode before = api.failedByDestination().getFirst();
        assertThat(before.get("destinationId").stringValue()).isEqualTo(billing.getId().toString());

        int retried = api.bulkRetried(billing.getId());

        assertThat(retried).isEqualTo(3).isEqualTo(before.get("count").intValue());
        JsonNode after = api.read();
        assertThat(after.get("failed").get("total").longValue()).isEqualTo(1);
        assertThat(after.get("failed").get("byDestination"))
                .extracting(row -> row.get("destinationId").stringValue())
                .containsExactly(crm.getId().toString());
        assertThat(after.get("queue").get("pending").longValue()).isEqualTo(3);
    }

    @Test
    void numbersAreCountedAnewEveryTime() {
        UUID event = data.event(source).getId();
        assertThat(api.read().get("failed").get("total").longValue()).isZero();

        UUID failed = api.failed(event, toBilling);
        assertThat(api.read().get("failed").get("total").longValue()).isEqualTo(1);

        jdbc.sql("DELETE FROM deliveries WHERE id = ?").param(failed).update();
        api.delivery(event, toBilling, "RETRYING");
        JsonNode last = api.read();
        assertThat(last.get("failed").get("total").longValue()).isZero();
        assertThat(last.get("queue").get("retrying").longValue()).isEqualTo(1);
    }

    @Test
    void answerNamesADestinationByItsIdOnly() {
        api.failed(data.event(source).getId(), toBilling);

        assertThat(textOf(api.stats())).doesNotContain("billing.test").doesNotContain("hooks");
    }

    // What the URL takes

    @Test
    void parameterIsRefusedSoThatNothingLooksNarrowedByIt() {
        api.failed(data.event(source).getId(), toBilling);

        assertRefused(
                TestAdmin.signedIn(
                                mvc.get().uri("/api/stats?destination=" + billing.getId()), session)
                        .exchange(),
                "destination",
                NO_PARAMETERS);
        assertRefused(
                TestAdmin.signedIn(mvc.get().uri("/api/stats?state=FAILED&limit=5"), session)
                        .exchange(),
                "limit",
                NO_PARAMETERS);
        assertRefused(
                TestAdmin.signedIn(mvc.get().uri("/api/stats?x"), session).exchange(),
                "x",
                NO_PARAMETERS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
    void urlOfTheStatsTakesGetOnly(String method) {
        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method)).uri("/api/stats"), session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/stats/deliveries", "/api/stats/queue", "/api/stats.json"})
    void urlBelowTheStatsIs404(String uri) {
        assertNotFound(
                TestAdmin.signedIn(mvc.get().uri(uri), session).exchange(),
                "The API has nothing at this URL.");
    }

    // Who may

    @Test
    void apiKeyCanReadTheStats() {
        String key = TestAdmin.createKey(mvc, session);
        api.failed(data.event(source).getId(), toBilling);

        MvcTestResult result =
                mvc.get()
                        .uri("/api/stats")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .bodyJson()
                .extractingPath("$.failed.total")
                .isEqualTo(1);
    }

    @Test
    void nobodyReadsTheStatsWithoutSigningInOrAKey() {
        api.failed(data.event(source).getId(), toBilling);

        MvcTestResult result = mvc.get().uri("/api/stats").exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result)).doesNotContain("queue").doesNotContain("failed");
    }

    @Test
    void keyThatWasRevokedReadsNoStats() {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();

        MvcTestResult result =
                mvc.get()
                        .uri("/api/stats")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(textOf(result)).doesNotContain("queue");
    }

    // Helpers

    /** Stores that many deliveries in the state, each of an event of its own. */
    private void store(String state, int howMany) {
        for (int i = 0; i < howMany; i++) {
            api.delivery(data.event(source).getId(), toBilling, state);
        }
    }
}
