package org.postfly.delivery;

import java.time.Instant;
import java.util.UUID;

/**
 * How many deliveries to a destination failed and were not sent again: one row of {@link
 * DeliveryRepository#countFailedByDestination}.
 *
 * @param firstFailedAt when the first of them failed
 * @param lastFailedAt when the last of them failed
 */
public record FailedCount(
        UUID destinationId, long count, Instant firstFailedAt, Instant lastFailedAt) {}
