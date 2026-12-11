package org.postfly.delivery;

import java.util.UUID;

/**
 * A delivery that does not exist yet. See {@link Delivery} for the fields.
 *
 * @param state {@link DeliveryState#PENDING} for a delivery to send, or {@link
 *     DeliveryState#FILTERED} for one the connection's filter rules ruled out. A delivery cannot
 *     start in any other state.
 */
public record NewDelivery(
        UUID eventId,
        UUID connectionId,
        UUID destinationId,
        DeliveryState state,
        DeliveryOrigin origin,
        UUID replayOf) {

    public NewDelivery {
        if (state != DeliveryState.PENDING && state != DeliveryState.FILTERED) {
            throw new IllegalArgumentException(
                    "A new delivery is PENDING or FILTERED, not " + state);
        }
    }
}
