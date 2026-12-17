package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The three counts of {@link DeliveryRepository} that the stats are made of, by themselves: which
 * rows each of them answers. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class DeliveryCountTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private TransactionTemplate transaction;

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
        data.deleteEverything();
    }

    // What waits

    @Test
    void waitingDeliveriesAreCountedByTheirState() {
        store("PENDING", 3);
        store("RETRYING", 2);
        store("IN_FLIGHT", 4);
        store("SUCCEEDED", 5);
        store("FAILED", 6);
        store("FILTERED", 7);

        assertThat(deliveries.countWaitingByState())
                .containsExactlyInAnyOrder(
                        new WaitingCount(DeliveryState.PENDING, 3),
                        new WaitingCount(DeliveryState.RETRYING, 2));
    }

    @Test
    void stateThatNoDeliveryWaitsInHasNoRow() {
        assertThat(deliveries.countWaitingByState()).isEmpty();

        store("RETRYING", 1);
        store("SUCCEEDED", 1);

        assertThat(deliveries.countWaitingByState())
                .containsExactly(new WaitingCount(DeliveryState.RETRYING, 1));
    }

    // What is being sent

    @Test
    void deliveriesInFlightAreCounted() {
        assertThat(deliveries.countInFlight()).isZero();

        store("IN_FLIGHT", 3);
        store("PENDING", 2);
        store("RETRYING", 2);
        store("FAILED", 2);

        assertThat(deliveries.countInFlight()).isEqualTo(3);
    }

    // What failed

    @Test
    void failedDeliveriesAreCountedForEachDestinationWithTheirFirstAndLastFailure() {
        Destination crm = data.destination("https://crm.test/hooks");
        Connection toCrm = data.connection(source, crm);
        Connection alsoToCrm = data.connection(data.source("invoices"), crm);
        data.connection(source, data.destination("https://archive.test/hooks"));
        UUID event = data.event(source).getId();
        rows.failed(event, connection, NOON);
        rows.failed(event, toCrm, NOON.plusSeconds(60));
        rows.failed(event, alsoToCrm, NOON.minusSeconds(60));
        rows.failed(event, toCrm, NOON.plusSeconds(30));
        rows.delivery(event, connection, "SUCCEEDED");
        rows.delivery(event, toCrm, "RETRYING");

        assertThat(deliveries.countFailedByDestination())
                .containsExactly(
                        new FailedCount(
                                crm.getId(), 3, NOON.minusSeconds(60), NOON.plusSeconds(60)),
                        new FailedCount(destination.getId(), 1, NOON, NOON));
    }

    @Test
    void failedDeliveryThatADeliveryRepeatsIsNotCounted() {
        UUID event = data.event(source).getId();
        rows.failed(event, connection, NOON);
        rows.repeatOf(rows.failed(event, connection, NOON.plusSeconds(1)), "replay", "PENDING");
        rows.repeatOf(
                rows.failed(event, connection, NOON.plusSeconds(2)), "manual_retry", "SUCCEEDED");
        UUID failedTwice = rows.failed(event, connection, NOON.plusSeconds(3));
        UUID retry = rows.repeatOf(failedTwice, "manual_retry", "FAILED");
        Instant retryFailedAt =
                jdbc.sql("SELECT updated_at FROM deliveries WHERE id = ?")
                        .param(retry)
                        .query(OffsetDateTime.class)
                        .single()
                        .toInstant();

        List<FailedCount> counted = deliveries.countFailedByDestination();

        assertThat(counted)
                .as("the one that nothing repeats, and the retry that failed too")
                .containsExactly(new FailedCount(destination.getId(), 2, NOON, retryFailedAt));
    }

    @Test
    void nothingFailedHasNoRow() {
        store("SUCCEEDED", 2);
        rows.repeatOf(
                rows.failed(data.event(source).getId(), connection), "manual_retry", "PENDING");

        assertThat(deliveries.countFailedByDestination()).isEmpty();
    }

    /** What the count says failed is what a bulk retry retries, for every destination. */
    @Test
    void bulkRetryRetriesWhatIsCountedAsFailed() {
        Destination crm = data.destination("https://crm.test/hooks");
        Connection toCrm = data.connection(source, crm);
        UUID event = data.event(source).getId();
        rows.failed(event, connection);
        rows.failed(event, connection);
        rows.repeatOf(rows.failed(event, connection), "replay", "FAILED");
        rows.repeatOf(rows.failed(event, connection), "manual_retry", "SUCCEEDED");
        rows.failed(event, toCrm);
        rows.repeatOf(rows.failed(event, toCrm), "replay", "SUCCEEDED");

        for (FailedCount counted : deliveries.countFailedByDestination()) {
            assertThat(deliveries.retryFailed(counted.destinationId(), null, null))
                    .as("retried at destination %s", counted.destinationId())
                    .isEqualTo((int) counted.count());
        }
        assertThat(deliveries.countFailedByDestination()).isEmpty();
        assertThat(deliveries.countWaitingByState())
                .containsExactly(new WaitingCount(DeliveryState.PENDING, 4));
    }

    @Test
    void destinationWithTheMostFailuresComesFirstAndOfTwoWithAsManyTheOlderOne() {
        Destination second = data.destination("https://b.test/hooks");
        Destination third = data.destination("https://c.test/hooks");
        Connection toSecond = data.connection(source, second);
        Connection toThird = data.connection(source, third);
        UUID event = data.event(source).getId();
        List<UUID> failed = new ArrayList<>();
        failed.add(rows.failed(event, connection));
        failed.add(rows.failed(event, toSecond));
        failed.add(rows.failed(event, toThird));
        failed.add(rows.failed(event, toSecond));
        // The table no longer has the deliveries in the order of their ids.
        data.storeDeliveriesAgainNewestFirst(failed);

        assertThat(deliveries.countFailedByDestination())
                .extracting(FailedCount::destinationId)
                .containsExactly(second.getId(), destination.getId(), third.getId());
    }

    /**
     * Destinations with as many failures have no order by themselves: the database hands them over
     * as it counted them. Counted with a hash table, as it counts when there are many deliveries,
     * that is no order at all.
     */
    @Test
    void destinationsWithAsManyFailuresComeOldestFirstHoweverTheDatabaseCountedThem() {
        List<UUID> oldestFirst = new ArrayList<>();
        List<Connection> to = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Destination another = data.destination("https://d" + i + ".test/hooks");
            oldestFirst.add(another.getId());
            to.add(data.connection(source, another));
        }
        UUID event = data.event(source).getId();
        for (Connection connection : to.reversed()) {
            rows.failed(event, connection);
        }

        List<FailedCount> counted =
                transaction.execute(status -> {
                    // Sorting the deliveries by destination to count them would hand the
                    // destinations over in the order of their ids, by the way.
                    jdbc.sql("SET LOCAL enable_sort = off").update();
                    return deliveries.countFailedByDestination();
                });

        assertThat(counted)
                .extracting(FailedCount::destinationId)
                .containsExactlyElementsOf(oldestFirst);
    }

    // Helpers

    /** Stores that many deliveries in the state, each of an event of its own. */
    private void store(String state, int howMany) {
        for (int i = 0; i < howMany; i++) {
            rows.delivery(data.event(source).getId(), connection, state);
        }
    }
}
