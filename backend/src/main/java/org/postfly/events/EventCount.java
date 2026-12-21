package org.postfly.events;

import java.util.UUID;

/**
 * How many events a source received in a part of a period: one row of {@link
 * EventRepository#countBySourceInParts}.
 */
public interface EventCount {

    /** The part of the period, 1 for the first. */
    int getPart();

    UUID getSourceId();

    long getCount();
}
