package org.postfly.delivery;

/**
 * Where a delivery is in its life. The names are the values stored in {@code deliveries.state}.
 *
 * <pre>
 * PENDING -> IN_FLIGHT -> SUCCEEDED
 *               |
 *               +-> RETRYING -> IN_FLIGHT -> ...
 *               |
 *               +-> FAILED
 * </pre>
 */
public enum DeliveryState {
    /** Waiting for its first attempt. */
    PENDING,
    /** A worker has claimed it and is sending it. */
    IN_FLIGHT,
    /** The last attempt failed and another one is scheduled. */
    RETRYING,
    /** The destination answered with a 2xx status. Final. */
    SUCCEEDED,
    /** It will not be tried again: the error cannot be retried or the attempts ran out. Final. */
    FAILED,
    /** The connection's filter rules did not match the event, so it is never sent. Final. */
    FILTERED
}
