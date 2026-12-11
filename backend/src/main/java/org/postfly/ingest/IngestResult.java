package org.postfly.ingest;

import java.util.UUID;

/** What became of a request to an inbound URL. */
public sealed interface IngestResult {

    /** The request was stored as a new event. */
    record Accepted(UUID eventId) implements IngestResult {}

    /**
     * The source had already stored this webhook, so nothing new was stored.
     *
     * @param eventId the event that was stored the first time
     */
    record Duplicate(UUID eventId) implements IngestResult {}

    /**
     * The source's verifier refused the request. Nothing was stored.
     *
     * @param reason why, for the log. Not for the sender of the request.
     */
    record Rejected(String reason) implements IngestResult {}

    /** No enabled source has this slug. */
    record UnknownSource() implements IngestResult {}
}
