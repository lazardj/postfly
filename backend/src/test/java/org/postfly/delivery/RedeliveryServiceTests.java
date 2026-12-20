package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.postfly.common.ApiException;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.sources.SourceRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The order in which {@link RedeliveryService} asks the database, which no request over HTTP can
 * show: what a new delivery belongs to is kept from being deleted before the delivery is stored,
 * the source first, and all of it in one transaction. The database is not here. {@link
 * RedeliveryLockTests} has what the locks do, the endpoint tests have the whole.
 */
class RedeliveryServiceTests {

    private static final UUID SOURCE = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000a1");
    private static final UUID EVENT = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000e1");
    private static final UUID CONNECTION = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000c1");
    private static final UUID DESTINATION = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000d1");
    private static final UUID FAILED = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000f1");
    private static final UUID NEW = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000f2");

    private final DeliveryRepository deliveries = mock(DeliveryRepository.class);
    private final EventRepository events = mock(EventRepository.class);
    private final SourceRepository sources = mock(SourceRepository.class);
    private final ConnectionRepository connections = mock(ConnectionRepository.class);
    private final DestinationRepository destinations = mock(DestinationRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final RedeliveryService service =
            new RedeliveryService(
                    deliveries,
                    events,
                    sources,
                    connections,
                    destinations,
                    mock(DeliveryMetrics.class),
                    new TransactionTemplate(transactions));

    private final JsonMapper json = JsonMapper.shared();

    // A replay

    @Test
    void replayKeepsTheSourceThenTheEventThenTheConnectionsBeforeItStoresADelivery() {
        thereIsAnEvent();
        Connection connection = connection(true);
        when(connections.lockBySourceId(SOURCE)).thenReturn(List.of(connection));
        when(deliveries.insert(any(NewDelivery.class))).thenReturn(NEW);
        Delivery stored = delivery(NEW, DeliveryState.PENDING, DeliveryOrigin.REPLAY);
        when(deliveries.findById(NEW)).thenReturn(Optional.of(stored));

        assertThat(service.replay(EVENT, replayOfAll()).orElseThrow())
                .extracting(delivery -> delivery.id())
                .containsExactly(NEW);

        InOrder order = inOrder(transactions, events, sources, connections, deliveries);
        order.verify(transactions).getTransaction(any());
        order.verify(events).findSourceId(EVENT);
        order.verify(sources).lockAgainstDeletion(List.of(SOURCE));
        order.verify(events).lockIfPresent(EVENT);
        order.verify(events).findById(EVENT);
        order.verify(connections).lockBySourceId(SOURCE);
        order.verify(deliveries).findByEventIdOrderById(EVENT);
        order.verify(deliveries)
                .insert(
                        new NewDelivery(
                                EVENT,
                                CONNECTION,
                                DESTINATION,
                                DeliveryState.PENDING,
                                DeliveryOrigin.REPLAY,
                                null));
        order.verify(deliveries).findById(NEW);
        order.verify(transactions).commit(any());
    }

    @Test
    void replayOfAnEventThatIsNotThereKeepsNothingAndStoresNothing() {
        when(events.findSourceId(EVENT)).thenReturn(Optional.empty());

        assertThat(service.replay(EVENT, replayOfAll())).isEmpty();

        verifyNoInteractions(sources, connections, deliveries);
        verify(events, never()).lockIfPresent(any());
    }

    /** The source went between the read of its id and the lock: the event went with it. */
    @Test
    void replayOfAnEventWhoseSourceIsGoneByTheTimeItIsKeptStoresNothing() {
        when(events.findSourceId(EVENT)).thenReturn(Optional.of(SOURCE));
        when(sources.lockAgainstDeletion(List.of(SOURCE))).thenReturn(List.of());

        assertThat(service.replay(EVENT, replayOfAll())).isEmpty();

        verify(events, never()).lockIfPresent(any());
        verifyNoInteractions(connections, deliveries);
    }

    @Test
    void replayOfAnEventThatIsGoneByTheTimeItIsKeptStoresNothing() {
        when(events.findSourceId(EVENT)).thenReturn(Optional.of(SOURCE));
        when(sources.lockAgainstDeletion(List.of(SOURCE))).thenReturn(List.of(SOURCE));
        when(events.lockIfPresent(EVENT)).thenReturn(false);

        assertThat(service.replay(EVENT, replayOfAll())).isEmpty();

        verify(events, never()).findById(any());
        verifyNoInteractions(connections, deliveries);
    }

    /** A list that cannot be used is refused before anything is asked of the database. */
    @Test
    void replayWithAListThatCannotBeUsedAsksTheDatabaseNothing() {
        JsonFields fields =
                JsonFields.of(
                        json.readTree("{\"connectionIds\": []}"),
                        RedeliveryService.FIELDS_OF_A_REPLAY);

        assertThatThrownBy(() -> service.replay(EVENT, fields))
                .isInstanceOf(InvalidInputException.class);

        verifyNoInteractions(transactions, events, sources, connections, deliveries);
    }

    @Test
    void replayThatIsRefusedInsideTheTransactionStoresNothingAndIsRolledBack() {
        thereIsAnEvent();
        Connection disabled = connection(false);
        when(connections.lockBySourceId(SOURCE)).thenReturn(List.of(disabled));

        assertThatThrownBy(() -> service.replay(EVENT, replayOfAll()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("no enabled connection");

        verify(deliveries, never()).insert(any(NewDelivery.class));
        verify(transactions).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test
    void replayWithoutAnIdFindsNoEvent() {
        assertThat(service.replay(null, replayOfAll())).isEmpty();

        verifyNoInteractions(transactions, events, sources, connections, deliveries);
    }

    // A retry

    @Test
    void retryKeepsTheSourcesThenTheEventThenTheConnectionsBeforeItStoresTheRetry() {
        Delivery failed = delivery(FAILED, DeliveryState.FAILED, DeliveryOrigin.INGEST);
        when(deliveries.findById(FAILED)).thenReturn(Optional.of(failed));
        when(connections.findSourceIdsByDestinationId(DESTINATION)).thenReturn(List.of(SOURCE));
        when(events.lockIfPresent(EVENT)).thenReturn(true);
        when(deliveries.retry(FAILED)).thenReturn(Optional.of(NEW));
        Delivery stored = delivery(NEW, DeliveryState.PENDING, DeliveryOrigin.MANUAL_RETRY);
        when(deliveries.findById(NEW)).thenReturn(Optional.of(stored));

        assertThat(service.retry(FAILED).orElseThrow().id()).isEqualTo(NEW);

        InOrder order = inOrder(transactions, sources, events, connections, deliveries);
        order.verify(transactions).getTransaction(any());
        order.verify(deliveries).findById(FAILED);
        order.verify(connections).findSourceIdsByDestinationId(DESTINATION);
        order.verify(sources).lockAgainstDeletion(List.of(SOURCE));
        order.verify(events).lockIfPresent(EVENT);
        order.verify(connections).lockByDestinationId(DESTINATION);
        order.verify(deliveries).retry(FAILED);
        order.verify(deliveries).findById(NEW);
        order.verify(transactions).commit(any());
    }

    @Test
    void retryOfADeliveryThatDidNotFailKeepsNothingAndStoresNothing() {
        Delivery pending = delivery(FAILED, DeliveryState.PENDING, DeliveryOrigin.INGEST);
        when(deliveries.findById(FAILED)).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.retry(FAILED)).isInstanceOf(ApiException.class);

        verify(deliveries, never()).retry(any());
        verifyNoInteractions(sources, events, connections);
    }

    /** The delivery went with its connection between the read and the insert. */
    @Test
    void retryOfADeliveryThatIsGoneByTheTimeItIsStoredFindsNoDelivery() {
        Delivery failed = delivery(FAILED, DeliveryState.FAILED, DeliveryOrigin.INGEST);
        when(deliveries.findById(FAILED)).thenReturn(Optional.of(failed));
        when(events.lockIfPresent(EVENT)).thenReturn(true);
        when(deliveries.retry(FAILED)).thenReturn(Optional.empty());
        when(deliveries.findFirstByReplayOfIdOrderByIdDesc(FAILED)).thenReturn(Optional.empty());

        assertThat(service.retry(FAILED)).isEmpty();

        verify(deliveries).retry(FAILED);
    }

    /** The delivery went with its event, as an old one, between the read and the lock. */
    @Test
    void retryOfADeliveryWhoseEventIsGoneFindsNoDeliveryAndStoresNothing() {
        Delivery failed = delivery(FAILED, DeliveryState.FAILED, DeliveryOrigin.INGEST);
        when(deliveries.findById(FAILED)).thenReturn(Optional.of(failed));
        when(events.lockIfPresent(EVENT)).thenReturn(false);

        assertThat(service.retry(FAILED)).isEmpty();

        verify(deliveries, never()).retry(any());
    }

    @Test
    void retryWithoutAnIdFindsNoDelivery() {
        assertThat(service.retry(null)).isEmpty();

        verifyNoInteractions(transactions, deliveries, sources, connections);
    }

    // A bulk retry

    @Test
    void bulkRetryKeepsTheSourcesThenTheEventsThenTheConnectionsBeforeItStoresTheRetries() {
        Instant from = Instant.parse("2026-03-01T12:00:00Z");
        Instant to = Instant.parse("2026-03-01T13:00:00Z");
        when(destinations.existsById(DESTINATION)).thenReturn(true);
        when(connections.findSourceIdsByDestinationId(DESTINATION)).thenReturn(List.of(SOURCE));
        when(deliveries.retryFailed(DESTINATION, from, to)).thenReturn(7);

        int retried =
                service.retryFailed(
                        bulkRetry(
                                """
                                {"destinationId": "%s", "from": "2026-03-01T12:00:00Z",
                                 "to": "2026-03-01T13:00:00Z"}
                                """
                                        .formatted(DESTINATION)));

        assertThat(retried).isEqualTo(7);
        InOrder order = inOrder(transactions, destinations, sources, connections, deliveries);
        order.verify(transactions).getTransaction(any());
        order.verify(destinations).existsById(DESTINATION);
        order.verify(connections).findSourceIdsByDestinationId(DESTINATION);
        order.verify(sources).lockAgainstDeletion(List.of(SOURCE));
        order.verify(deliveries).lockEventsOfFailed(DESTINATION, from, to);
        order.verify(connections).lockByDestinationId(DESTINATION);
        order.verify(deliveries).retryFailed(DESTINATION, from, to);
        order.verify(transactions).commit(any());
    }

    @Test
    void bulkRetryForADestinationThatIsNotThereKeepsNothingAndStoresNothing() {
        when(destinations.existsById(DESTINATION)).thenReturn(false);

        assertThatThrownBy(() ->
                        service.retryFailed(
                                bulkRetry("{\"destinationId\": \"%s\"}".formatted(DESTINATION))))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("There is no destination with this id.");

        verifyNoInteractions(sources, connections, deliveries);
    }

    /** A request that cannot be used is refused before anything is asked of the database. */
    @Test
    void bulkRetryThatCannotBeUsedAsksTheDatabaseNothing() {
        assertThatThrownBy(() ->
                        service.retryFailed(
                                bulkRetry(
                                        "{\"destinationId\": \"%s\", \"to\": \"soon\"}"
                                                .formatted(DESTINATION))))
                .isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> service.retryFailed(bulkRetry("{\"from\": null}")))
                .isInstanceOf(InvalidInputException.class);

        verifyNoInteractions(transactions, destinations, sources, connections, deliveries);
    }

    // Helpers

    private void thereIsAnEvent() {
        Event event = mock(Event.class);
        when(event.getHeaders()).thenReturn(List.of());
        when(event.getBody()).thenReturn(new byte[0]);
        when(events.findSourceId(EVENT)).thenReturn(Optional.of(SOURCE));
        when(sources.lockAgainstDeletion(List.of(SOURCE))).thenReturn(List.of(SOURCE));
        when(events.lockIfPresent(EVENT)).thenReturn(true);
        when(events.findById(EVENT)).thenReturn(Optional.of(event));
    }

    private static Connection connection(boolean enabled) {
        Destination destination = mock(Destination.class);
        when(destination.getId()).thenReturn(DESTINATION);
        Connection connection = mock(Connection.class);
        when(connection.getId()).thenReturn(CONNECTION);
        when(connection.getDestination()).thenReturn(destination);
        when(connection.isEnabled()).thenReturn(enabled);
        return connection;
    }

    private static Delivery delivery(UUID id, DeliveryState state, DeliveryOrigin origin) {
        Connection connection = connection(true);
        Destination destination = connection.getDestination();
        Event event = mock(Event.class);
        when(event.getId()).thenReturn(EVENT);
        Delivery delivery = mock(Delivery.class);
        when(delivery.getId()).thenReturn(id);
        when(delivery.getEvent()).thenReturn(event);
        when(delivery.getConnection()).thenReturn(connection);
        when(delivery.getDestination()).thenReturn(destination);
        when(delivery.getState()).thenReturn(state);
        when(delivery.getOrigin()).thenReturn(origin);
        return delivery;
    }

    private JsonFields replayOfAll() {
        return JsonFields.of(json.readTree("{}"), RedeliveryService.FIELDS_OF_A_REPLAY);
    }

    private JsonFields bulkRetry(String body) {
        return JsonFields.of(json.readTree(body), RedeliveryService.FIELDS_OF_A_BULK_RETRY);
    }
}
