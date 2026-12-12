package org.postfly.connections;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.InvalidInputException;
import org.postfly.connections.filter.FilterRules;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Creates, changes and deletes connections. Everything a connection is saved with is checked here
 * first, so a connection in the database can always be used.
 */
@Service
public class ConnectionService {

    static final int MAX_NAME_LENGTH = 200;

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
     * @throws InvalidInputException if the source or the destination does not exist, or a setting
     *     cannot be used
     */
    public Connection create(UUID sourceId, UUID destinationId, ConnectionSettings settings) {
        ConnectionSettings checked = checked(settings);
        Source source =
                Optional.ofNullable(sourceId)
                        .flatMap(sources::findById)
                        .orElseThrow(() ->
                                new InvalidInputException(
                                        "sourceId", "There is no source with this id"));
        Destination destination =
                Optional.ofNullable(destinationId)
                        .flatMap(destinations::findById)
                        .orElseThrow(() ->
                                new InvalidInputException(
                                        "destinationId", "There is no destination with this id"));
        Connection connection = new Connection(source, destination);
        apply(checked, connection);
        try {
            return connections.saveAndFlush(connection);
        } catch (DataIntegrityViolationException e) {
            // Deleted by someone else between the check above and the insert.
            throw new InvalidInputException(
                    null, "The source or the destination does not exist any more");
        }
    }

    /**
     * Replaces the settings of a connection. Its source and destination stay as they are.
     *
     * @return the changed connection, or empty if there is no connection with this id
     * @throws InvalidInputException if a setting cannot be used. Nothing is changed then.
     */
    public Optional<Connection> update(UUID id, ConnectionSettings settings) {
        ConnectionSettings checked = checked(settings);
        if (id == null) {
            return Optional.empty();
        }
        try {
            return transaction.execute(tx ->
                    connections
                            .findById(id)
                            .map(connection -> {
                                apply(checked, connection);
                                return connections.saveAndFlush(connection);
                            }));
        } catch (ObjectOptimisticLockingFailureException e) {
            // Deleted by someone else between the read and the write.
            return Optional.empty();
        }
    }

    /**
     * Deletes a connection with its deliveries. The events stay.
     *
     * @return whether there was a connection with this id
     */
    public boolean delete(UUID id) {
        return connections.deleteWithId(id) > 0;
    }

    public Optional<Connection> find(UUID id) {
        return Optional.ofNullable(id).flatMap(connections::findById);
    }

    /** All connections, oldest first. */
    public List<Connection> list() {
        return connections.findAllByOrderById();
    }

    /** The connections of one source, enabled or not, oldest first. */
    public List<Connection> listForSource(UUID sourceId) {
        return connections.findBySourceIdOrderById(sourceId);
    }

    private static void apply(ConnectionSettings checked, Connection connection) {
        connection.rename(checked.name());
        connection.setFilterRules(checked.filterRules());
        connection.setRetryPolicy(checked.retryPolicy());
        connection.setEnabled(checked.enabled());
    }

    /**
     * The settings in the form they are stored in.
     *
     * <ul>
     *   <li>The name without spaces around it, or {@code null} if nothing is left.
     *   <li>The filter rules as they were given, or {@code null} if there are none.
     *   <li>The retry policy with every field written out, so that the stored policy shows what
     *       applies even where the default was taken.
     * </ul>
     *
     * @throws InvalidInputException if a setting cannot be used
     */
    private static ConnectionSettings checked(ConnectionSettings settings) {
        String name = settings.name() == null ? "" : settings.name().strip();
        if (name.length() > MAX_NAME_LENGTH) {
            throw new InvalidInputException(
                    "name", "The name can be at most " + MAX_NAME_LENGTH + " characters long");
        }
        JsonNode filterRules =
                FilterRules.parse(settings.filterRules()).isEmpty() ? null : settings.filterRules();
        JsonNode retryPolicy = RetryPolicy.parse(settings.retryPolicy()).toJson();
        return new ConnectionSettings(
                name.isEmpty() ? null : name, filterRules, retryPolicy, settings.enabled());
    }
}
