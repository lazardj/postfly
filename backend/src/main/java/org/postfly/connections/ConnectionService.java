package org.postfly.connections;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.common.Names;
import org.postfly.connections.filter.FilterRules;
import org.postfly.connections.filter.InvalidFilterRulesException;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Creates, changes and deletes connections. Everything a connection is saved with is checked here
 * first, so a connection in the database can always be used.
 *
 * <p>A connection is created and changed by the fields that a request names:
 *
 * <ul>
 *   <li>A change leaves alone what it does not name. It takes away what it names as {@code null}:
 *       the name, the filter rules. A retry policy that is named as {@code null} goes back to the
 *       one that a connection starts with.
 *   <li>The filter rules and the retry policy are each replaced as a whole. A policy that names
 *       some of its fields gets the others from {@link RetryPolicy#DEFAULT}, and not from the
 *       policy that the connection had.
 *   <li>A connection keeps its source and its destination for life. No change names them.
 * </ul>
 *
 * <p>What a change means for the events:
 *
 * <ul>
 *   <li>The filter rules and {@code enabled} count when an event arrives. A change does nothing to
 *       the deliveries of the events that came before it.
 *   <li>The retry policy counts when an attempt has failed. A change applies to every delivery of
 *       the connection that is still under way.
 * </ul>
 */
@Service
public class ConnectionService {

    static final String SOURCE_ID = "sourceId";
    static final String DESTINATION_ID = "destinationId";
    static final String NAME = "name";
    static final String FILTER_RULES = "filterRules";
    static final String RETRY_POLICY = "retryPolicy";
    static final String ENABLED = "enabled";

    /** The fields that a request for a new connection can name. */
    public static final Set<String> FIELDS_OF_A_NEW_ONE =
            Set.of(SOURCE_ID, DESTINATION_ID, NAME, FILTER_RULES, RETRY_POLICY, ENABLED);

    /** The fields that a change can name. */
    public static final Set<String> FIELDS_OF_A_CHANGE =
            Set.of(NAME, FILTER_RULES, RETRY_POLICY, ENABLED);

    /**
     * How many filter rules a connection can have. Every event of the source is held against every
     * one of them while it is received.
     */
    static final int MAX_RULES = 100;

    /** How long the filter rules of a connection can be, in bytes of JSON. */
    static final int MAX_RULES_BYTES = 64 * 1024;

    static final String NUL_IN_RULES_MESSAGE =
            "The filter rules cannot have a NUL character, which JSON writes as \\u0000.";

    private static final char NUL = '\u0000';

    static final String NO_SUCH_SOURCE_MESSAGE = "There is no source with this id.";
    static final String NO_SUCH_DESTINATION_MESSAGE = "There is no destination with this id.";
    static final String GONE_MEANWHILE_MESSAGE =
            "The source or the destination does not exist any more.";

    private static final Logger log = LoggerFactory.getLogger(ConnectionService.class);

    private final ConnectionRepository connections;
    private final SourceRepository sources;
    private final DestinationRepository destinations;
    private final TransactionTemplate transaction;

    ConnectionService(
            ConnectionRepository connections,
            SourceRepository sources,
            DestinationRepository destinations,
            TransactionTemplate transaction) {
        this.connections = connections;
        this.sources = sources;
        this.destinations = destinations;
        this.transaction = transaction;
    }

    /**
     * Connects a source to a destination. A source can have several connections, also to the same
     * destination, for example with different filter rules.
     *
     * <p>The source and the destination have to be named. A field that is left out, or sent as
     * {@code null}, gets what a new connection starts with: no name, no filter rules, the retry
     * policy {@link RetryPolicy#DEFAULT}, enabled.
     *
     * @throws InvalidInputException if the source or the destination does not exist, or a value
     *     cannot be used. Nothing is stored then.
     */
    public Connection create(JsonFields sent) {
        JsonFields fields = sent.withoutNulls();
        Source source =
                id(fields, SOURCE_ID, "A connection needs a source. Send its id as sourceId.")
                        .flatMap(sources::findById)
                        .orElseThrow(
                                () -> new InvalidInputException(SOURCE_ID, NO_SUCH_SOURCE_MESSAGE));
        Destination destination =
                id(
                                fields,
                                DESTINATION_ID,
                                "A connection needs a destination. Send its id as destinationId.")
                        .flatMap(destinations::findById)
                        .orElseThrow(() ->
                                new InvalidInputException(
                                        DESTINATION_ID, NO_SUCH_DESTINATION_MESSAGE));
        Connection connection = new Connection(source, destination);
        apply(fields, connection);
        Connection created;
        try {
            created = connections.saveAndFlush(connection);
        } catch (DataIntegrityViolationException e) {
            // Deleted by someone else between the check above and the insert.
            throw new InvalidInputException(null, GONE_MEANWHILE_MESSAGE);
        }
        log.info("A connection was created (id {})", created.getId());
        return created;
    }

    /**
     * Changes what the request names, and leaves the rest of the connection as it is.
     *
     * @return the changed connection, or empty if there is no connection with this id
     * @throws InvalidInputException if a value cannot be used. Nothing is changed then.
     */
    public Optional<Connection> update(UUID id, JsonFields fields) {
        Optional<Connection> changed =
                transaction.execute(tx ->
                        connections
                                .lockById(id)
                                .map(connection -> {
                                    apply(fields, connection);
                                    return connections.saveAndFlush(connection);
                                }));
        if (changed.isPresent() && !fields.names().isEmpty()) {
            log.info("A connection was changed (id {}): {}", id, String.join(", ", fields.names()));
        }
        return changed;
    }

    /**
     * Deletes a connection with its deliveries. The events stay.
     *
     * @return whether there was a connection with this id
     */
    public boolean delete(UUID id) {
        boolean deleted = connections.deleteWithId(id) > 0;
        if (deleted) {
            log.info("A connection was deleted (id {})", id);
        }
        return deleted;
    }

    public Optional<Connection> find(UUID id) {
        return Optional.ofNullable(id).flatMap(connections::findById);
    }

    /**
     * The connections, oldest first.
     *
     * @param sourceId for the connections of one source only, or {@code null}
     * @param destinationId for the connections to one destination only, or {@code null}
     */
    public List<Connection> list(UUID sourceId, UUID destinationId) {
        if (sourceId != null && destinationId != null) {
            return connections.findBySourceIdAndDestinationIdOrderById(sourceId, destinationId);
        }
        if (sourceId != null) {
            return connections.findBySourceIdOrderById(sourceId);
        }
        if (destinationId != null) {
            return connections.findByDestinationIdOrderById(destinationId);
        }
        return connections.findAllByOrderById();
    }

    /**
     * The retry policy that the deliveries of the connection go by, with every field written out.
     * That is the stored one. If the stored one cannot be used, because it got into the database
     * some other way than through this class, it is the policy that a connection starts with, as
     * for the deliveries.
     */
    public JsonNode retryPolicyOf(Connection connection) {
        try {
            return RetryPolicy.parse(connection.getRetryPolicy()).toJson();
        } catch (InvalidInputException e) {
            return RetryPolicy.DEFAULT.toJson();
        }
    }

    /**
     * Makes the connection what the fields say.
     *
     * @param connection a connection as it is stored, or a new one that has nothing yet but what
     *     every connection starts with
     */
    private static void apply(JsonFields fields, Connection connection) {
        if (fields.has(NAME)) {
            connection.rename(Names.optional(NAME, fields.text(NAME)));
        }
        if (fields.has(FILTER_RULES)) {
            connection.setFilterRules(checkedRules(fields.list(FILTER_RULES)));
        }
        if (fields.has(RETRY_POLICY)) {
            // Stored with every field written out, so that the row shows what applies even where
            // the request left a field to its default.
            connection.setRetryPolicy(RetryPolicy.parse(fields.object(RETRY_POLICY)).toJson());
        }
        if (fields.has(ENABLED)) {
            Boolean enabled = fields.truth(ENABLED);
            if (enabled == null) {
                throw new InvalidInputException(
                        ENABLED, "The value of %s must be true or false.".formatted(ENABLED));
            }
            connection.setEnabled(enabled);
        }
    }

    /**
     * The id that a field names.
     *
     * @return the id, or empty if the text of the field is not the id of anything
     * @throws InvalidInputException if the field is not there, or has a value that is not text
     */
    private static Optional<UUID> id(JsonFields fields, String field, String whenMissing) {
        if (!fields.has(field)) {
            throw new InvalidInputException(field, whenMissing);
        }
        try {
            return Optional.of(UUID.fromString(fields.text(field)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The rules in the form they are stored in: as they were given, or {@code null} if there are
     * none.
     *
     * @param rules a JSON list, or {@code null}
     * @throws InvalidFilterRulesException if the rules cannot be used
     */
    private static JsonNode checkedRules(JsonNode rules) {
        if (rules == null || rules.isEmpty()) {
            return null;
        }
        // Before a rule is read: reading one takes more than counting them.
        if (rules.size() > MAX_RULES) {
            throw new InvalidFilterRulesException(
                    "A connection can have up to %d filter rules.".formatted(MAX_RULES));
        }
        if (rules.toString().getBytes(StandardCharsets.UTF_8).length > MAX_RULES_BYTES) {
            throw new InvalidFilterRulesException(
                    "The filter rules are too long. Written as JSON, they can have up to %d bytes."
                            .formatted(MAX_RULES_BYTES));
        }
        // PostgreSQL keeps the rules as jsonb, which has no place for this character and fails
        // when it is given one.
        if (hasNul(rules)) {
            throw new InvalidFilterRulesException(NUL_IN_RULES_MESSAGE);
        }
        FilterRules.parse(rules);
        return rules;
    }

    /** Whether a text or the name of a field has the character, however deep it is. */
    private static boolean hasNul(JsonNode json) {
        if (json.isString()) {
            return json.stringValue().indexOf(NUL) >= 0;
        }
        for (String name : json.propertyNames()) {
            if (name.indexOf(NUL) >= 0) {
                return true;
            }
        }
        for (JsonNode inside : json) {
            if (hasNul(inside)) {
                return true;
            }
        }
        return false;
    }
}
