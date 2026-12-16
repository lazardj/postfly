package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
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
import org.postfly.common.JsonFields;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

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

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private final ExecutorService others = Executors.newVirtualThreadPerTaskExecutor();

    @AfterEach
    void cleanUp() {
        others.shutdownNow();
        data.deleteEverything();
    }

    // An event is routed, and the connection is changed or deleted

    @Test
    void connectionIsNotDeletedWhileAnEventIsRoutedThroughIt() throws Exception {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Event event = data.event(source);

        Future<Boolean> deletion =
                transaction.execute(status -> {
                    assertThat(connections.lockEnabledBySourceId(source.getId()))
                            .extracting(Connection::getId)
                            .containsExactly(connection.getId());
                    Future<Boolean> started =
                            others.submit(() -> service.delete(connection.getId()));
                    data.awaitThatItWaits(started);
                    // The connection is still there, so this cannot fail.
                    data.delivery(event, connection);
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                .as("the deletion goes ahead once the routing is done")
                .isTrue();
        assertThat(connections.findById(connection.getId())).isEmpty();
        assertThat(deliveries.findByEventIdOrderById(event.getId()))
                .as("the delivery goes with its connection")
                .isEmpty();
    }

    /** Routing needs a connection to stay, not to stay as it is. */
    @Test
    void connectionCanBeChangedWhileAnEventIsRoutedThroughIt() {
        Source source = data.source("orders");
        UUID id = data.connection(source, data.destination()).getId();

        transaction.executeWithoutResult(status -> {
            assertThat(connections.lockEnabledBySourceId(source.getId())).hasSize(1);
            Future<?> change =
                    others.submit(() ->
                            service.update(
                                    id, fields("{\"name\": \"Disabled\", \"enabled\": false}")));
            try {
                // Without waiting for this transaction to end.
                change.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new AssertionError("The change did not go through", e);
            }
        });

        Connection found = connections.findById(id).orElseThrow();
        assertThat(found.getName()).isEqualTo("Disabled");
        assertThat(found.isEnabled()).isFalse();
    }

    /** An event is not kept waiting for someone who changes a connection of its source. */
    @Test
    void eventIsRoutedWhileAChangeOfTheConnectionIsUnderWay() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Event event = data.event(source);

        List<UUID> routedThrough =
                transaction.execute(status -> {
                    Connection locked = connections.lockById(connection.getId()).orElseThrow();
                    locked.rename("Renamed meanwhile");
                    connections.saveAndFlush(locked);
                    Future<List<UUID>> routing =
                            others.submit(() ->
                                    transaction.execute(other -> {
                                        List<UUID> enabled =
                                                connections
                                                        .lockEnabledBySourceId(source.getId())
                                                        .stream()
                                                        .map(Connection::getId)
                                                        .toList();
                                        data.delivery(event, connection);
                                        return enabled;
                                    }));
                    try {
                        return routing.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new AssertionError("The event waited for the change", e);
                    }
                });

        assertThat(routedThrough).containsExactly(connection.getId());
        assertThat(deliveries.findByEventIdOrderById(event.getId())).hasSize(1);
    }

    // Two changes, or a change and a deletion

    /** Neither change is lost, although each one writes the whole connection. */
    @Test
    void twoChangesOfDifferentFieldsAtTheSameMomentBothHold() throws Exception {
        UUID id = data.connection(data.source("orders"), data.destination()).getId();

        Future<Optional<Connection>> second =
                transaction.execute(status -> {
                    Connection locked = connections.lockById(id).orElseThrow();
                    Future<Optional<Connection>> other =
                            others.submit(() -> service.update(id, fields("{\"enabled\": false}")));
                    data.awaitThatItWaits(other);
                    locked.rename("Renamed meanwhile");
                    connections.saveAndFlush(locked);
                    return other;
                });

        Optional<Connection> changed = second.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        assertThat(changed).isPresent();
        assertThat(changed.get().getName())
                .as("the second change answers with what the first one left")
                .isEqualTo("Renamed meanwhile");
        Connection found = connections.findById(id).orElseThrow();
        assertThat(found.getName()).isEqualTo("Renamed meanwhile");
        assertThat(found.isEnabled()).isFalse();
    }

    @Test
    void deletionWaitsForAChangeThatIsUnderWay() throws Exception {
        UUID id = data.connection(data.source("orders"), data.destination()).getId();

        Future<Boolean> deletion =
                transaction.execute(status -> {
                    connections.lockById(id).orElseThrow();
                    Future<Boolean> other = others.submit(() -> service.delete(id));
                    data.awaitThatItWaits(other);
                    return other;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(connections.count()).isZero();
    }

    @Test
    void changeOfAConnectionThatIsDeletedMeanwhileFindsNoConnection() throws Exception {
        UUID id = data.connection(data.source("orders"), data.destination()).getId();

        Future<Optional<Connection>> change =
                transaction.execute(status -> {
                    assertThat(connections.deleteWithId(id)).isEqualTo(1);
                    Future<Optional<Connection>> other =
                            others.submit(() -> service.update(id, fields("{\"name\": \"b\"}")));
                    data.awaitThatItWaits(other);
                    return other;
                });

        assertThat(change.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(connections.count()).isZero();
    }

    private JsonFields fields(String body) {
        return JsonFields.of(json.readTree(body), ConnectionService.FIELDS_OF_A_CHANGE);
    }
}
