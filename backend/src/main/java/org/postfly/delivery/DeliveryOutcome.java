package org.postfly.delivery;

import java.time.Duration;

/** What an attempt means for its delivery. */
public sealed interface DeliveryOutcome {

    /** The destination took the delivery. Nothing more is sent. */
    record Succeeded() implements DeliveryOutcome {}

    /**
     * The attempt failed and the delivery is tried again.
     *
     * @param delay how long to wait before the next attempt
     */
    record Retry(Duration delay) implements DeliveryOutcome {}

    /** The attempt failed and the delivery is not tried again. */
    record Failed() implements DeliveryOutcome {}
}
