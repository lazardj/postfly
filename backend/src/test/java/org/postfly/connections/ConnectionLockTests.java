package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What happens when a connection is changed while an event is being routed through it. These tests
 * use two database sessions at once, so they commit their rows and clean up afterwards.
 */
@IntegrationTest
class ConnectionLockTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Autowired private ConnectionRepository connections;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void connectionIsNotDeletedWhileAnEventIsRoutedThroughIt() throws Exception {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Event event = data.event(source);

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            Future<Boolean> deletion =
                    transaction.execute(status -> {
                        assertThat(connections.lockEnabledBySourceId(source.getId()))
                                .containsExactly(connection);
                        Future<Boolean> started =
                                otherSession.submit(() -> connections.delete(connection.id()));
                        awaitThatItWaits(started);
                        // The connection is still there, so this cannot fail.
                        data.delivery(event, connection);
                        return started;
                    });

            assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                    .as("the deletion goes ahead once the routing is done")
                    .isTrue();
        }
        assertThat(connections.findById(connection.id())).isEmpty();
        assertThat(deliveries.findByEventId(event.id()))
                .as("the delivery goes with its connection")
                .isEmpty();
    }

    @Test
    void connectionCanBeChangedWhileAnEventIsRoutedThroughIt() throws Exception {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Connection disabled =
                new Connection(
                        connection.id(),
                        connection.sourceId(),
                        connection.destinationId(),
                        connection.name(),
                        connection.filterRules(),
                        connection.retryPolicy(),
                        false,
                        connection.createdAt(),
                        connection.updatedAt());

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                connections.lockEnabledBySourceId(source.getId());
                Future<?> change = otherSession.submit(() -> connections.update(disabled));
                try {
                    // Without waiting for this transaction to end.
                    change.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new AssertionError("The change did not go through", e);
                }
            });
        }
        assertThat(connections.findById(connection.id()).orElseThrow().enabled()).isFalse();
    }

    /** Returns once the other session is waiting for a row that this transaction holds. */
    private void awaitThatItWaits(Future<?> otherSession) {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (sessionsWaitingForALock() == 0) {
            if (otherSession.isDone()) {
                fail("The connection was deleted while an event was being routed through it");
            }
            if (System.nanoTime() > deadline) {
                fail("The deletion neither finished nor waited");
            }
            Thread.onSpinWait();
        }
    }

    /**
     * How many sessions wait for a lock right now. This reads pg_locks, which is always current.
     * pg_stat_activity is not: inside a transaction, PostgreSQL keeps showing the copy it made when
     * the transaction first looked, so a wait that starts later never shows up there.
     */
    private long sessionsWaitingForALock() {
        return jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted")
                .query(Long.class)
                .single();
    }
}
