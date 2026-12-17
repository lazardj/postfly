package org.postfly.connections;

import org.postfly.connections.filter.FilterRules;
import org.postfly.connections.filter.FilterSubject;
import org.postfly.connections.filter.InvalidFilterRulesException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Whether an event goes through a connection, by the filter rules that the connection has now. An
 * event that arrives and an event that is replayed are both held against them here, so that both go
 * by one rule.
 */
public final class ConnectionFilter {

    private static final Logger log = LoggerFactory.getLogger(ConnectionFilter.class);

    private ConnectionFilter() {}

    /**
     * @param subject the event's headers and body
     * @return whether the event matches the filter rules of the connection. A connection without
     *     rules lets every event through. One whose rules cannot be used lets none through.
     */
    public static boolean matches(Connection connection, FilterSubject subject) {
        try {
            return FilterRules.parse(connection.getFilterRules()).matches(subject);
        } catch (InvalidFilterRulesException e) {
            // Rules are checked when a connection is saved, so these got into the database some
            // other way. Sending everything could deliver what the rules were meant to keep out.
            // A filtered delivery stays visible and nothing is lost.
            log.warn(
                    "Connection {} has filter rules that cannot be used, so its deliveries are"
                            + " filtered: {}",
                    connection.getId(),
                    e.getMessage());
            return false;
        }
    }
}
