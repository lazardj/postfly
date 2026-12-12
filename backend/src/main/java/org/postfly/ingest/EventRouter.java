package org.postfly.ingest;

import java.util.UUID;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.connections.filter.FilterRules;
import org.postfly.connections.filter.FilterSubject;
import org.postfly.connections.filter.InvalidFilterRulesException;
import org.postfly.delivery.DeliveryOrigin;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.delivery.NewDelivery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Decides where a new event goes, by creating its deliveries. */
@Component
class EventRouter {

    private static final Logger log = LoggerFactory.getLogger(EventRouter.class);

    private final ConnectionRepository connections;
    private final DeliveryRepository deliveries;

    EventRouter(ConnectionRepository connections, DeliveryRepository deliveries) {
        this.connections = connections;
        this.deliveries = deliveries;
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
                    matches(connection, subject) ? DeliveryState.PENDING : DeliveryState.FILTERED;
            deliveries.insert(
                    new NewDelivery(
                            eventId,
                            connection.getId(),
                            connection.getDestination().getId(),
                            state,
                            DeliveryOrigin.INGEST,
                            null));
        }
    }

    private static boolean matches(Connection connection, FilterSubject subject) {
        try {
            return FilterRules.parse(connection.getFilterRules()).matches(subject);
        } catch (InvalidFilterRulesException e) {
            // Rules are checked when a connection is saved, so these got into the database some
            // other way. Sending everything could deliver what the rules were meant to keep out.
            // A filtered delivery stays visible and nothing is lost.
            log.warn(
                    "Connection {} has filter rules that cannot be used, so its deliveries are"
                            + " filtered: {}",
                    connection.getId(),
                    e.getMessage());
            return false;
        }
    }
}
