package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.destinations.DestinationRepository;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What happens when two database sessions work on the same connection at once: one routes an event
 * through it or changes it, the other changes or deletes it. These tests commit their rows and
 * clean up afterwards.
 */
@IntegrationTest
class ConnectionLockTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Autowired private ConnectionRepository connections;

    @Autowired private ConnectionService service;

    @Autowired private SourceRepository sources;

    @Autowired private DestinationRepository destinations;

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
            Future<Integer> deletion =
                    transaction.execute(status -> {
                        assertThat(connections.lockEnabledBySourceId(source.getId()))
                                .extracting(Connection::getId)
                                .containsExactly(connection.getId());
                        Future<Integer> started =
                                otherSession.submit(
                                        () -> connections.deleteWithId(connection.getId()));
                        data.awaitThatItWaits(started);
                        // The connection is still there, so this cannot fail.
                        data.delivery(event, connection);
                        return started;
                    });

            assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                    .as("the deletion goes ahead once the routing is done")
                    .isEqualTo(1);
        }
        assertThat(connections.findById(connection.getId())).isEmpty();
        assertThat(deliveries.findByEventIdOrderById(event.getId()))
                .as("the delivery goes with its connection")
                .isEmpty();
    }

    @Test
    void connectionCanBeChangedWhileAnEventIsRoutedThroughIt() throws Exception {
        Source source = data.source("orders");
        UUID id = data.connection(source, data.destination()).getId();
        ConnectionSettings disabled = new ConnectionSettings("Disabled", null, null, false);

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                assertThat(connections.lockEnabledBySourceId(source.getId())).hasSize(1);
                Future<?> change = otherSession.submit(() -> service.update(id, disabled));
                try {
                    // Without waiting for this transaction to end.
                    change.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new AssertionError("The change did not go through", e);
                }
            });
        }
        Connection found = connections.findById(id).orElseThrow();
        assertThat(found.getName()).isEqualTo("Disabled");
        assertThat(found.isEnabled()).isFalse();
    }

    /**
     * The connection is deleted between the read and the write of a change. That moment cannot be
     * hit on purpose, so the read is made to wait until another session has deleted it.
     */
    @Test
    void changeOfAConnectionThatIsDeletedMeanwhileSaysThatThereIsNone() {
        UUID id = data.connection(data.source("orders"), data.destination()).getId();

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            ConnectionRepository deletedAfterTheRead = mock(delegatesTo(connections));
            doAnswer(
                            read -> {
                                Optional<Connection> found = connections.findById(id);
                                otherSession
                                        .submit(() -> connections.deleteWithId(id))
                                        .get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
                                return found;
                            })
                    .when(deletedAfterTheRead)
                    .findById(id);
            ConnectionService racing =
                    new ConnectionService(deletedAfterTheRead, sources, destinations, transaction);

            assertThat(racing.update(id, new ConnectionSettings("Changed", null, null, false)))
                    .isEmpty();
        }
        assertThat(connections.findById(id)).isEmpty();
    }
}
