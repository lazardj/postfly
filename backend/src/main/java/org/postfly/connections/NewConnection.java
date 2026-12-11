package org.postfly.connections;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** The values for a connection that does not exist yet. See {@link Connection} for the fields. */
public record NewConnection(
        UUID sourceId,
        UUID destinationId,
        String name,
        JsonNode filterRules,
        JsonNode retryPolicy,
        boolean enabled) {}
