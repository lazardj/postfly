package org.postfly.stats;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What came in and what was tried in a period, part by part.
 *
 * @param period the period, as the request named it
 * @param timeZone the time zone whose hours and days the parts begin at
 * @param parts the parts of the period, the earliest first. The last one has the moment of the
 *     request in it, and ends after it.
 */
record Activity(String period, String timeZone, List<Part> parts) {

    /**
     * @param start when the part begins
     * @param end when it ends, which is when the next one begins
     * @param events how many webhooks each source stored in the part, the source with the most
     *     first. A source that stored none is left out.
     * @param attempts how many attempts to send a delivery were made in the part, by what they came
     *     to
     */
    record Part(Instant start, Instant end, List<SourceEvents> events, Attempts attempts) {}

    /** How many webhooks the source stored in a part. */
    record SourceEvents(UUID sourceId, long count) {}

    /**
     * @param succeeded the attempts that the destination answered with a 2xx status. Each one ended
     *     its delivery.
     * @param otherStatus the attempts that it answered with another status
     * @param noAnswer the attempts that got no answer: a timeout, a refused connection, an address
     *     that Postfly does not send to
     */
    record Attempts(long succeeded, long otherStatus, long noAnswer) {

        static final Attempts NONE = new Attempts(0, 0, 0);
    }
}
