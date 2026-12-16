package org.postfly.events;

import java.time.Instant;
import java.util.UUID;

/**
 * Where an event stands in the list of events: by the time it was received, and by its id among the
 * events of the same moment. A row of {@link EventRepository#findPage}.
 */
public interface EventPlace {

    UUID getId();

    Instant getReceivedAt();
}
