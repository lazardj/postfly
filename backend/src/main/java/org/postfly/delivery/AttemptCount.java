package org.postfly.delivery;

/**
 * How many attempts were made in a part of a period, by what they came to: one row of {@link
 * DeliveryAttemptRepository#countByResultInParts}.
 */
public interface AttemptCount {

    /** The part of the period, 1 for the first. */
    int getPart();

    /** The attempts that the destination answered with a 2xx status, which took the delivery. */
    long getSucceeded();

    /** The attempts that the destination answered with another status. */
    long getOtherStatus();

    /** The attempts that got no answer: a timeout, a refused connection, a blocked address. */
    long getNoAnswer();
}
