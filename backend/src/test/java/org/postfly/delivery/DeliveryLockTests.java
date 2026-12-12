package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What happens when two database sessions want the same delivery at once. These tests commit their
 * rows and clean up afterwards.
 */
@IntegrationTest
class DeliveryLockTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    /**
     * A worker that claims must not stand still because another one claims at the same moment. It
     * passes over what the other one is taking, and takes what else is due.
     */
    @Test
    void claimPassesOverADeliveryThatAnotherSessionIsTaking() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        UUID beingTaken = data.delivery(data.event(source), connection).getId();
        UUID free = data.delivery(data.event(source), connection).getId();

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            List<UUID> claimed =
                    transaction.execute(status -> {
                        jdbc.sql("SELECT id FROM deliveries WHERE id = ? FOR UPDATE")
                                .param(beingTaken)
                                .query(UUID.class)
                                .single();
                        Future<List<UUID>> claim = otherSession.submit(this::claimEverythingDue);
                        try {
                            // Without waiting for this transaction to end.
                            return claim.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new AssertionError("The claim did not come back", e);
                        }
                    });

            assertThat(claimed).containsExactly(free);
        }
        assertThat(deliveries.findById(beingTaken).orElseThrow().getState())
                .isEqualTo(DeliveryState.PENDING);
    }

    /**
     * A result that comes after its claim ran out is still stored as an attempt of the delivery.
     * The delivery is locked for that, so that it cannot be deleted between the check that it is
     * there and the storing of the attempt.
     */
    @Test
    void lockedDeliveryIsNotDeletedBeforeTheTransactionEnds() throws Exception {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        UUID id = data.delivery(data.event(source), connection).getId();

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            Future<Integer> deletion =
                    transaction.execute(status -> {
                        assertThat(deliveries.lockIfPresent(id)).isTrue();
                        Future<Integer> started = otherSession.submit(() -> delete(id));
                        data.awaitThatItWaits(started);
                        // The delivery is still there, so this cannot fail.
                        attempts.saveAndFlush(
                                new DeliveryAttempt(
                                        deliveries.getReferenceById(id),
                                        1,
                                        200,
                                        5,
                                        List.of(),
                                        "ok",
                                        null));
                        return started;
                    });

            assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                    .as("the deletion goes ahead once the attempt is stored")
                    .isEqualTo(1);
        }
        assertThat(deliveries.findById(id)).isEmpty();
        assertThat(attempts.findByDeliveryId(id))
                .as("the attempt goes with its delivery")
                .isEmpty();
    }

    private List<UUID> claimEverythingDue() {
        return deliveries.claimDue(10, Duration.ofSeconds(30), Map.of()).stream()
                .map(Delivery::getId)
                .toList();
    }

    private int delete(UUID id) {
        return jdbc.sql("DELETE FROM deliveries WHERE id = ?").param(id).update();
    }
}
