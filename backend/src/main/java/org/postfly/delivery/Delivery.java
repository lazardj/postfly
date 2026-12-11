package org.postfly.delivery;

import java.time.Instant;
import java.util.UUID;

/**
 * One event going to one destination through one connection.
 *
 * @param destinationId the connection's destination, copied here so the delivery worker does not
 *     have to look it up
 * @param replayOf the delivery this one repeats, for a replay or a manual retry, otherwise {@code
 *     null}
 * @param attemptCount how many attempts have been started
 * @param nextAttemptAt when the delivery is due, while it is waiting, otherwise {@code null}
 * @param lockedUntil until when a worker holds the delivery, while it is in flight, otherwise
 *     {@code null}
 * @param lastStatus the HTTP status of the latest attempt, or {@code null} if it got no response
 * @param lastError what went wrong in the latest attempt, or {@code null}
 */
public record Delivery(
        UUID id,
        UUID eventId,
        UUID connectionId,
        UUID destinationId,
        DeliveryState state,
        DeliveryOrigin origin,
        UUID replayOf,
        int attemptCount,
        Instant nextAttemptAt,
        Instant lockedUntil,
        Integer lastStatus,
        String lastError,
        Instant createdAt,
        Instant updatedAt) {}
