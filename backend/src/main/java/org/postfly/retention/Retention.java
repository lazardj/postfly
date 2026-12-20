package org.postfly.retention;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.postfly.connections.ConnectionRepository;
import org.postfly.events.EventOfSource;
import org.postfly.events.EventRepository;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes old events, with their deliveries and the attempts of those.
 *
 * <p>The events go a batch at a time, each batch in a transaction of its own, so that no lock is
 * held for long. A batch locks what it deletes in the order in which the deletion of a source takes
 * it: the sources, then the events, then the connections through which the events have deliveries.
 * A source or a connection that is being deleted at the same moment is waited for, and waits,
 * before either holds what the other needs. An event that something else holds, such as a replay
 * that stores deliveries of it, is left for the next time.
 */
@Service
public class Retention {

    /** How many events a batch deletes at most. */
    static final int BATCH_SIZE = 1000;

    private final EventRepository events;
    private final SourceRepository sources;
    private final ConnectionRepository connections;
    private final TransactionTemplate transaction;
    private final int batchSize;

    @Autowired
    Retention(
            EventRepository events,
            SourceRepository sources,
            ConnectionRepository connections,
            TransactionTemplate transaction) {
        this(events, sources, connections, transaction, BATCH_SIZE);
    }

    /**
     * @param batchSize how many events a batch deletes at most
     */
    Retention(
            EventRepository events,
            SourceRepository sources,
            ConnectionRepository connections,
            TransactionTemplate transaction,
            int batchSize) {
        this.events = events;
        this.sources = sources;
        this.connections = connections;
        this.transaction = transaction;
        this.batchSize = batchSize;
    }

    /**
     * Deletes the events that were received before the moment, the oldest first, a batch at a time.
     * It stops when they are gone, when a batch could delete none of those that are left, because
     * something else holds them, or when it is told to stop.
     *
     * @param goOn asked before each batch whether to delete another one
     * @return how many events were deleted
     */
    public long deleteReceivedBefore(Instant before, BooleanSupplier goOn) {
        if (before.isBefore(Instant.EPOCH)) {
            // No event is that old, and PostgreSQL takes no time before 4713 BC: a setting of
            // millions of days would come to one.
            return 0;
        }
        long deleted = 0;
        while (goOn.getAsBoolean()) {
            Batch batch = transaction.execute(tx -> deleteBatch(before));
            deleted += batch.deleted();
            if (batch.found() < batchSize || batch.deleted() == 0) {
                break;
            }
        }
        return deleted;
    }

    private Batch deleteBatch(Instant before) {
        List<EventOfSource> found = events.findReceivedBefore(before, batchSize);
        sources.lockAgainstDeletion(
                found.stream().map(EventOfSource::getSourceId).distinct().toList());
        // An event whose source was deleted in the meantime is gone, and not in this list.
        List<UUID> locked =
                events.lockForDeletion(found.stream().map(EventOfSource::getId).toList());
        connections.lockByEventIds(locked);
        int deleted = locked.isEmpty() ? 0 : events.deleteWithIds(locked);
        return new Batch(found.size(), deleted);
    }

    /**
     * @param found how many old events the batch found
     * @param deleted how many of them it deleted
     */
    private record Batch(int found, int deleted) {}
}
