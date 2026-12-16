package org.postfly.stats;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What is going on with the deliveries right now, in numbers: what the queue holds, and what failed
 * and waits for someone to look at it.
 *
 * @param queue the deliveries that are not at an end yet
 * @param failed the deliveries that failed and were not sent again
 */
record Stats(Queue queue, Failed failed) {

    /**
     * @param pending how many deliveries wait for their first attempt
     * @param inFlight how many are being sent right now
     * @param retrying how many wait for another attempt, after one that failed
     */
    record Queue(long pending, long inFlight, long retrying) {}

    /**
     * @param total how many deliveries failed and were not sent again, at all destinations
     * @param byDestination the same for each destination that has one, the destination with the
     *     most first
     */
    record Failed(long total, List<AtDestination> byDestination) {}

    /**
     * @param count how many deliveries to the destination failed and were not sent again. A bulk
     *     retry of the destination retries this many.
     * @param firstFailedAt when the first of them failed
     * @param lastFailedAt when the last of them failed
     */
    record AtDestination(
            UUID destinationId, long count, Instant firstFailedAt, Instant lastFailedAt) {}
}
