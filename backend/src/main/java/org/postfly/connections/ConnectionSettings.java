package org.postfly.connections;

import tools.jackson.databind.JsonNode;

/**
 * The parts of a connection that can be changed after it was created.
 *
 * @param name an optional label, or {@code null}
 * @param filterRules the rules an event must match to be delivered, as a JSON list, or {@code null}
 *     to deliver every event. See {@link org.postfly.connections.filter.FilterRules}.
 * @param retryPolicy how failed deliveries are retried, as a JSON object, or {@code null} for the
 *     default. See {@link RetryPolicy}.
 * @param enabled whether events are delivered through the connection
 */
public record ConnectionSettings(
        String name, JsonNode filterRules, JsonNode retryPolicy, boolean enabled) {}
