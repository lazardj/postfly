package org.postfly.connections;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Sends the events of one source to one destination. A source with several connections fans out to
 * several destinations.
 *
 * @param name an optional label, or {@code null}
 * @param filterRules the rules an event must match to be delivered, as a JSON array, or {@code
 *     null} to deliver every event
 * @param retryPolicy how failed deliveries are retried, as a JSON object
 */
public record Connection(
        UUID id,
        UUID sourceId,
        UUID destinationId,
        String name,
        JsonNode filterRules,
        JsonNode retryPolicy,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {}
