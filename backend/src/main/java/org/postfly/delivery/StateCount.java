package org.postfly.delivery;

import java.util.UUID;

/**
 * How many deliveries of an event are in a state: one row of {@link
 * DeliveryRepository#countByEventAndState}.
 */
public record StateCount(UUID eventId, DeliveryState state, long count) {}
