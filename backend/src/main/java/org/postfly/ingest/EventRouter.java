package org.postfly.ingest;

import java.util.UUID;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionFilter;
import org.postfly.connections.ConnectionRepository;
import org.postfly.connections.filter.FilterSubject;
import org.postfly.delivery.DeliveryMetrics;
import org.postfly.delivery.DeliveryOrigin;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.delivery.NewDelivery;
import org.springframework.stereotype.Component;

/** Decides where a new event goes, by creating its deliveries. */
@Component
class EventRouter {

    private final ConnectionRepository connections;
    private final DeliveryRepository deliveries;
    private final DeliveryMetrics metrics;

    EventRouter(
            ConnectionRepository connections,
            DeliveryRepository deliveries,
            DeliveryMetrics metrics) {
        this.connections = connections;
        this.deliveries = deliveries;
        this.metrics = metrics;
    }

    /**
     * Creates one delivery for each enabled connection of the event's source. A delivery is due at
     * once if the event matches the connection's filter rules. If it does not, the delivery is
     * stored as filtered: it shows what happened to the event, and it is never sent.
     *
     * <p>Call this in the transaction that stores the event.
     *
     * @param subject the event's headers and body, for the filter rules
     */
    void route(UUID eventId, UUID sourceId, FilterSubject subject) {
        for (Connection connection : connections.lockEnabledBySourceId(sourceId)) {
            DeliveryState state =
                    ConnectionFilter.matches(connection, subject)
                            ? DeliveryState.PENDING
                            : DeliveryState.FILTERED;
            deliveries.insert(
                    new NewDelivery(
                            eventId,
                            connection.getId(),
                            connection.getDestination().getId(),
                            state,
                            DeliveryOrigin.INGEST,
                            null));
            metrics.entered(state, 1);
        }
    }
}
