package org.postfly.connections;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.InvalidInputException;
import org.postfly.connections.filter.FilterRules;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.SourceRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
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

    ConnectionService(
            ConnectionRepository connections,
            SourceRepository sources,
            DestinationRepository destinations) {
        this.connections = connections;
        this.sources = sources;
        this.destinations = destinations;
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
        if (sourceId == null || sources.findById(sourceId).isEmpty()) {
            throw new InvalidInputException("sourceId", "There is no source with this id");
        }
        if (destinationId == null || destinations.findById(destinationId).isEmpty()) {
            throw new InvalidInputException(
                    "destinationId", "There is no destination with this id");
        }
        try {
            return connections.insert(
                    new NewConnection(
                            sourceId,
                            destinationId,
                            checked.name(),
                            checked.filterRules(),
                            checked.retryPolicy(),
                            checked.enabled()));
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
        return connections
                .findById(id)
                .flatMap(existing ->
                        connections.update(
                                new Connection(
                                        existing.id(),
                                        existing.sourceId(),
                                        existing.destinationId(),
                                        checked.name(),
                                        checked.filterRules(),
                                        checked.retryPolicy(),
                                        checked.enabled(),
                                        existing.createdAt(),
                                        existing.updatedAt())));
    }

    /**
     * Deletes a connection with its deliveries. The events stay.
     *
     * @return whether there was a connection with this id
     */
    public boolean delete(UUID id) {
        return connections.delete(id);
    }

    public Optional<Connection> find(UUID id) {
        return connections.findById(id);
    }

    /** All connections, oldest first. */
    public List<Connection> list() {
        return connections.findAll();
    }

    /** The connections of one source, enabled or not, oldest first. */
    public List<Connection> listForSource(UUID sourceId) {
        return connections.findBySourceId(sourceId);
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
