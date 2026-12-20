package org.postfly.events;

import java.util.UUID;

/** An event and the source that it came to. A row of {@link EventRepository#findReceivedBefore}. */
public interface EventOfSource {

    UUID getId();

    UUID getSourceId();
}
