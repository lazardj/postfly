package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The two statements of {@link DeliveryRepository} that retry failed deliveries, by themselves:
 * what each of them checks without the service in front of it, and what it does when it meets
 * another retry of the same delivery that is not committed yet. These tests commit their rows and
 * clean up afterwards.
 */
@IntegrationTest
class DeliveryRetryTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final UUID UNKNOWN = UUID.fromString("0193a6b2-7c1e-7000-8000-000000000001");
    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final ExecutorService others = Executors.newVirtualThreadPerTaskExecutor();
    private RedeliveryApi rows;
    private Source source;
    private Destination destination;
    private Connection connection;

    @BeforeEach
    void setUp() {
        data.deleteEverything();
        rows = new RedeliveryApi(null, null, jdbc);
        source = data.source("orders");
        destination = data.destination("https://billing.test/hooks");
        connection = data.connection(source, destination);
    }

    @AfterEach
    void cleanUp() {
        others.shutdownNow();
        data.deleteEverything();
    }

    // One delivery

    @Test
    void retryStoresADeliveryThatRepeatsTheFailedOneAndReturnsItsId() {
        UUID failed = rows.failed(data.event(source).getId(), connection);
        Map<String, Object> before = rows.row(failed);

        Optional<UUID> retry = deliveries.retry(failed);

        assertThat(retry).isPresent();
        assertThat(rows.repeatsOf(failed)).containsExactly(retry.get());
        Map<String, Object> row = rows.row(retry.get());
        assertThat(row.get("event_id")).isEqualTo(before.get("event_id"));
        assertThat(row.get("connection_id")).isEqualTo(connection.getId());
        assertThat(row.get("destination_id")).isEqualTo(destination.getId());
        assertThat(row.get("state")).isEqualTo("PENDING");
        assertThat(row.get("origin")).isEqualTo("manual_retry");
        assertThat(row.get("attempt_count")).isEqualTo(0);
        assertThat(row.get("next_attempt_at")).isEqualTo(row.get("created_at"));
        assertThat(rows.row(failed)).as("the failed one is as it was").isEqualTo(before);
    }

    /** The statement checks this itself, whatever its caller has read before. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FILTERED"})
    void retryOfADeliveryThatDidNotFailStoresNothing(String state) {
        UUID id = rows.delivery(data.event(source).getId(), connection, state);

        assertThat(deliveries.retry(id)).isEmpty();

        assertThat(rows.deliveries()).isEqualTo(1);
    }

    @Test
    void retryOfADeliveryThatIsNotThereStoresNothing() {
        rows.failed(data.event(source).getId(), connection);

        assertThat(deliveries.retry(UNKNOWN)).isEmpty();
        assertThat(deliveries.retry(connection.getId())).isEmpty();

        assertThat(rows.deliveries()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"replay", "manual_retry"})
    void retryOfADeliveryThatIsRepeatedAlreadyStoresNothing(String origin) {
        UUID failed = rows.failed(data.event(source).getId(), connection);
        UUID another = rows.failed(data.event(source).getId(), connection);
        rows.repeatOf(failed, origin, "FAILED");

        assertThat(deliveries.retry(failed)).isEmpty();
        assertThat(deliveries.retry(another)).as("nothing repeats this one").isPresent();

        assertThat(rows.repeatsOf(failed)).hasSize(1);
    }

    /**
     * Two retries at the same moment both find that nothing repeats the delivery yet. The second
     * one to store waits for the first, and then leaves it at that. It does not fail.
     */
    @Test
    void retryThatMeetsAnotherRetryOfTheSameDeliveryWaitsAndThenStoresNothing() throws Exception {
        UUID failed = rows.failed(data.event(source).getId(), connection);

        Future<Optional<UUID>> second =
                transaction.execute(status -> {
                    assertThat(deliveries.retry(failed)).isPresent();
                    Future<Optional<UUID>> started = others.submit(() -> deliveries.retry(failed));
                    data.awaitThatItWaits(started);
                    return started;
                });

        assertThat(second.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(rows.repeatsOf(failed)).hasSize(1);
    }

    /** If the first retry is taken back, the second one is the retry. */
    @Test
    void retryThatMeetsAnotherRetryThatIsRolledBackStoresTheRetry() throws Exception {
        UUID failed = rows.failed(data.event(source).getId(), connection);

        Future<Optional<UUID>> second =
                transaction.execute(status -> {
                    assertThat(deliveries.retry(failed)).isPresent();
                    Future<Optional<UUID>> started = others.submit(() -> deliveries.retry(failed));
                    data.awaitThatItWaits(started);
                    status.setRollbackOnly();
                    return started;
                });

        Optional<UUID> stored = second.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        assertThat(stored).isPresent();
        assertThat(rows.repeatsOf(failed)).containsExactly(stored.get());
    }

    // The latest delivery that repeats one

    @Test
    void latestDeliveryThatRepeatsOneIsFoundAmongSeveral() {
        UUID failed = rows.failed(data.event(source).getId(), connection);
        UUID another = rows.failed(data.event(source).getId(), connection);
        UUID first = rows.repeatOf(failed, "replay", "SUCCEEDED");
        UUID second = rows.repeatOf(failed, "replay", "FAILED");
        UUID third = rows.repeatOf(failed, "manual_retry", "PENDING");
        rows.repeatOf(another, "replay", "PENDING");
        // The table no longer has the deliveries in the order of their ids.
        data.storeDeliveriesAgainNewestFirst(List.of(first, second, third));

        assertThat(deliveries.findFirstByReplayOfIdOrderByIdDesc(failed))
                .map(Delivery::getId)
                .contains(third);
        assertThat(deliveries.findFirstByReplayOfIdOrderByIdDesc(third)).isEmpty();
        assertThat(deliveries.findFirstByReplayOfIdOrderByIdDesc(UNKNOWN)).isEmpty();
    }

    // Every failed delivery to a destination

    @Test
    void bulkRetryReturnsHowManyDeliveriesItRetried() {
        Connection elsewhere = data.connection(source, data.destination("https://crm.test/hooks"));
        UUID first = rows.failed(data.event(source).getId(), connection, NOON);
        UUID second = rows.failed(data.event(source).getId(), connection, NOON.plusSeconds(60));
        UUID toAnother = rows.failed(data.event(source).getId(), elsewhere, NOON);
        rows.delivery(data.event(source).getId(), connection, "RETRYING");

        assertThat(deliveries.retryFailed(destination.getId(), null, null)).isEqualTo(2);
        assertThat(deliveries.retryFailed(destination.getId(), null, null)).isZero();
        assertThat(deliveries.retryFailed(UNKNOWN, null, null)).isZero();

        assertThat(rows.repeatsOf(first)).hasSize(1);
        assertThat(rows.repeatsOf(second)).hasSize(1);
        assertThat(rows.repeatsOf(toAnother)).isEmpty();
        assertThat(rows.deliveries()).isEqualTo(4 + 2);
    }

    @Test
    void bulkRetryTakesTheDeliveriesThatFailedFromTheFirstMomentOnAndBeforeTheSecond() {
        UUID early = rows.failed(data.event(source).getId(), connection, NOON.minusNanos(1000));
        UUID atTheStart = rows.failed(data.event(source).getId(), connection, NOON);
        UUID atTheEnd = rows.failed(data.event(source).getId(), connection, NOON.plusSeconds(60));

        int retried = deliveries.retryFailed(destination.getId(), NOON, NOON.plusSeconds(60));

        assertThat(retried).isEqualTo(1);
        assertThat(rows.repeatsOf(early)).isEmpty();
        assertThat(rows.repeatsOf(atTheStart)).hasSize(1);
        assertThat(rows.repeatsOf(atTheEnd)).isEmpty();
    }

    /**
     * A bulk retry that comes to a delivery which someone is retrying right now waits there, and
     * then leaves that one out. It does not fail, and it retries the others.
     */
    @Test
    void bulkRetryThatMeetsARetryOfOneOfItsDeliveriesWaitsAndThenLeavesThatOneOut()
            throws Exception {
        UUID first = rows.failed(data.event(source).getId(), connection);
        UUID beingRetried = rows.failed(data.event(source).getId(), connection);
        UUID third = rows.failed(data.event(source).getId(), connection);

        Future<Integer> bulkRetry =
                transaction.execute(status -> {
                    assertThat(deliveries.retry(beingRetried)).isPresent();
                    Future<Integer> started =
                            others.submit(
                                    () -> deliveries.retryFailed(destination.getId(), null, null));
                    data.awaitThatItWaits(started);
                    return started;
                });

        assertThat(bulkRetry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(2);
        assertThat(rows.repeatsOf(first)).hasSize(1);
        assertThat(rows.repeatsOf(beingRetried)).hasSize(1);
        assertThat(rows.repeatsOf(third)).hasSize(1);
    }
}
