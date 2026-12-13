package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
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

    /**
     * Two instances can look for abandoned deliveries at the same moment, and an attempt can be
     * storing its late result just then. Nobody waits: what another session holds is passed over.
     */
    @Test
    void putBackPassesOverADeliveryThatAnotherSessionHolds() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        UUID held = data.delivery(data.event(source), connection).getId();
        UUID free = data.delivery(data.event(source), connection).getId();
        assertThat(claimEverythingDue()).hasSize(2);
        data.letTheClaimRunOut(held);
        data.letTheClaimRunOut(free);
        Callable<Integer> putBackAbandoned = deliveries::putBackAbandoned;

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            int putBack =
                    transaction.execute(status -> {
                        jdbc.sql("SELECT id FROM deliveries WHERE id = ? FOR UPDATE")
                                .param(held)
                                .query(UUID.class)
                                .single();
                        Future<Integer> other = otherSession.submit(putBackAbandoned);
                        try {
                            // Without waiting for this transaction to end.
                            return other.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new AssertionError("The statement did not come back", e);
                        }
                    });

            assertThat(putBack).isEqualTo(1);
        }
        assertThat(deliveries.findById(free).orElseThrow().getState())
                .isEqualTo(DeliveryState.RETRYING);
        assertThat(deliveries.findById(held).orElseThrow().getState())
                .isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(deliveries.putBackAbandoned()).as("found at the next look").isEqualTo(1);
    }

    /** Every instance of Postfly looks for abandoned deliveries, and all find the same ones. */
    @Test
    void deliveryIsPutBackOnceWhenSeveralSessionsLookAtTheSameMoment() throws Exception {
        int abandoned = 300;
        int sessions = 8;
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        for (int i = 0; i < abandoned; i++) {
            data.delivery(data.event(source), connection);
        }
        while (!claimEverythingDue().isEmpty()) {
            // A claim takes what the destination has room for, so this takes several.
        }
        jdbc.sql("UPDATE deliveries SET locked_until = now() - interval '1 second'").update();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> looking = new ArrayList<>();

        int putBack = 0;
        try (ExecutorService others = Executors.newFixedThreadPool(sessions)) {
            for (int i = 0; i < sessions; i++) {
                looking.add(
                        others.submit(() -> {
                            start.await();
                            return deliveries.putBackAbandoned();
                        }));
            }
            start.countDown();
            for (Future<Integer> look : looking) {
                putBack += look.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
            }
        }

        assertThat(putBack)
                .as("each delivery is counted by the one session that put it back")
                .isEqualTo(abandoned);
        assertThat(
                        jdbc.sql(
                                        """
                                        SELECT count(*) FROM deliveries
                                        WHERE state = 'RETRYING' AND attempt_count = 1
                                          AND next_attempt_at <= now() AND locked_until IS NULL
                                        """)
                                .query(Long.class)
                                .single())
                .isEqualTo(abandoned);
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
