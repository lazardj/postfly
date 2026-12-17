package org.postfly.delivery;

/**
 * How many deliveries wait for an attempt in a state: one row of {@link
 * DeliveryRepository#countWaitingByState}.
 */
public record WaitingCount(DeliveryState state, long count) {}
