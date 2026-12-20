package org.postfly.delivery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.postfly.common.ApiException;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionFilter;
import org.postfly.connections.ConnectionRepository;
import org.postfly.connections.filter.FilterSubject;
import org.postfly.destinations.DestinationRepository;
import org.postfly.events.Event;
import org.postfly.events.EventDeliveries.DeliveryView;
import org.postfly.events.EventRepository;
import org.postfly.logging.LogContext;
import org.postfly.sources.SourceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Sends again what was sent before, when a user asks for it. There are two ways, and both store new
 * deliveries. No delivery that there is gets changed: what happened stays as it was.
 *
 * <ul>
 *   <li>A <b>replay</b> routes an event again, as if it had just arrived: through the enabled
 *       connections that its source has now, held against the filter rules that they have now. A
 *       delivery that the rules keep out is stored as filtered. A request can name the connections
 *       to replay through. A replay always sends: two of them send the event twice.
 *   <li>A <b>retry</b> repeats one failed delivery: the same event through the same connection,
 *       with every attempt of the retry policy to go. Nothing is routed again, so neither the
 *       filter rules nor {@code enabled} count. A delivery is retried once. If the retry fails too,
 *       the retry is the one to retry. So a request that comes twice, and a bulk retry that is
 *       asked for again, send nothing twice.
 * </ul>
 *
 * <p>Each new delivery names the delivery that it repeats ({@link Delivery#getReplayOf()}): a retry
 * the failed one, a replay the latest delivery of the event through the same connection, if there
 * is one.
 *
 * <p>Everything here keeps what a new delivery belongs to from being deleted until the delivery is
 * stored, in the order in which a deletion takes it: the source first, then the event, then the
 * connections. Deleting a source takes its events and its connections with it, and a transaction
 * that held one of those and waited for another would wait for a deletion that waits for it.
 */
@Service
public class RedeliveryService {

    static final String CONNECTION_IDS = "connectionIds";
    static final String DESTINATION_ID = "destinationId";
    static final String FROM = "from";
    static final String TO = "to";

    /** The fields that a replay can name. */
    public static final Set<String> FIELDS_OF_A_REPLAY = Set.of(CONNECTION_IDS);

    /** The fields that a bulk retry can name. */
    public static final Set<String> FIELDS_OF_A_BULK_RETRY = Set.of(DESTINATION_ID, FROM, TO);

    /** The source of the event has no enabled connection, so a replay has nowhere to go. */
    public static final String NO_ENABLED_CONNECTION = "no_enabled_connection";

    /** The delivery did not fail, so there is nothing to retry. The details have its state. */
    public static final String NOT_FAILED = "delivery_not_failed";

    /** Another delivery repeats the delivery already. The details have the id of that one. */
    public static final String ALREADY_REPEATED = "delivery_already_repeated";

    /** The names in the details of the two errors above. */
    static final String STATE = "state";

    static final String REPEATED_BY = "repeatedBy";

    static final String NO_ENABLED_CONNECTION_MESSAGE =
            "The source of this event has no enabled connection, so there is nowhere to send the"
                    + " event.";
    static final String NO_IDS_MESSAGE =
            "The value of connectionIds must be a list of ids of connections.";
    static final String EMPTY_LIST_MESSAGE =
            "The value of connectionIds must name at least one connection. Leave the field out to"
                    + " replay through every enabled connection of the source.";
    static final String TWICE_MESSAGE = "The value of connectionIds names a connection twice.";
    static final String NOT_OF_THE_SOURCE_MESSAGE =
            "The value of connectionIds names a connection that the source of this event does not"
                    + " have.";
    static final String DISABLED_MESSAGE =
            "The value of connectionIds names a connection that is disabled. A replay goes through"
                    + " enabled connections only.";
    static final String NOT_FAILED_MESSAGE =
            "Only a failed delivery can be retried. To send an event again that did not fail,"
                    + " replay the event.";
    static final String ALREADY_REPEATED_MESSAGE =
            "This delivery was sent again already. If the delivery that repeats it failed too,"
                    + " retry that one.";
    static final String NO_DESTINATION_MESSAGE =
            "A bulk retry needs a destination. Send its id as destinationId.";
    static final String NO_SUCH_DESTINATION_MESSAGE = "There is no destination with this id.";

    private static final Logger log = LoggerFactory.getLogger(RedeliveryService.class);

    private final DeliveryRepository deliveries;
    private final EventRepository events;
    private final SourceRepository sources;
    private final ConnectionRepository connections;
    private final DestinationRepository destinations;
    private final DeliveryMetrics metrics;
    private final TransactionTemplate transaction;

    RedeliveryService(
            DeliveryRepository deliveries,
            EventRepository events,
            SourceRepository sources,
            ConnectionRepository connections,
            DestinationRepository destinations,
            DeliveryMetrics metrics,
            TransactionTemplate transaction) {
        this.deliveries = deliveries;
        this.events = events;
        this.sources = sources;
        this.connections = connections;
        this.destinations = destinations;
        this.metrics = metrics;
        this.transaction = transaction;
    }

    /**
     * Replays an event: stores a new delivery of it for every enabled connection of its source, or
     * for the connections that the request names.
     *
     * @param fields {@code connectionIds}: the ids of the connections to replay through. Left out
     *     or {@code null}, it is every enabled connection of the source.
     * @return the new deliveries, in the order of their connections, the oldest first. Empty if
     *     there is no event with this id.
     * @throws InvalidInputException if the list of connections cannot be used: it is empty, it
     *     names one twice, or it names one that the source does not have or that is disabled.
     *     Nothing is stored then.
     * @throws ApiException if no connection is named and the source has no enabled one
     */
    public Optional<List<DeliveryView>> replay(UUID eventId, JsonFields fields) {
        Set<UUID> named = named(fields.list(CONNECTION_IDS));
        if (eventId == null) {
            return Optional.empty();
        }
        Optional<List<DeliveryView>> replayed =
                transaction.execute(tx -> replayInTransaction(eventId, named));
        replayed.ifPresent(stored ->
                log.info(
                        "Event {} was replayed: {} new deliveries, {} of them filtered",
                        eventId,
                        stored.size(),
                        stored.stream().filter(RedeliveryService::isFiltered).count()));
        return replayed;
    }

    /**
     * Retries a failed delivery: stores a new delivery of the same event through the same
     * connection.
     *
     * @return the new delivery, or empty if there is no delivery with this id
     * @throws ApiException if the delivery did not fail, or if another delivery repeats it already.
     *     Nothing is stored then.
     */
    public Optional<DeliveryView> retry(UUID deliveryId) {
        if (deliveryId == null) {
            return Optional.empty();
        }
        Optional<DeliveryView> retried = transaction.execute(tx -> retryInTransaction(deliveryId));
        retried.ifPresent(retry ->
                log.info("Delivery {} was retried as delivery {}", deliveryId, retry.id()));
        return retried;
    }

    /**
     * Retries the failed deliveries to a destination that nothing repeats yet.
     *
     * @param fields {@code destinationId}, and the two limits {@code from} and {@code to}: for the
     *     deliveries that failed at the first moment or later, and before the second. A limit that
     *     is left out or {@code null} does not limit.
     * @return how many deliveries were retried
     * @throws InvalidInputException if no destination is named, there is none with the id, or a
     *     limit is not a time. Nothing is stored then.
     */
    public int retryFailed(JsonFields fields) {
        UUID destinationId = destinationId(fields);
        // In the body, so not in the URL, from where the other requests get their ids.
        LogContext.destination(destinationId);
        Instant from = fields.time(FROM);
        Instant to = fields.time(TO);
        int retried =
                transaction.execute(tx -> {
                    if (!destinations.existsById(destinationId)) {
                        throw new InvalidInputException(
                                DESTINATION_ID, NO_SUCH_DESTINATION_MESSAGE);
                    }
                    keepWhatDeliveriesBelongTo(
                            destinationId,
                            () -> {
                                deliveries.lockEventsOfFailed(destinationId, from, to);
                                return true;
                            });
                    int stored = deliveries.retryFailed(destinationId, from, to);
                    metrics.entered(DeliveryState.PENDING, stored);
                    return stored;
                });
        log.info("{} failed deliveries to destination {} were retried", retried, destinationId);
        return retried;
    }

    private Optional<List<DeliveryView>> replayInTransaction(UUID eventId, Set<UUID> named) {
        Optional<UUID> sourceId = events.findSourceId(eventId);
        if (sourceId.isEmpty()
                || sources.lockAgainstDeletion(List.of(sourceId.get())).isEmpty()
                || !events.lockIfPresent(eventId)) {
            return Optional.empty();
        }
        // There, because nothing deletes it any more until this transaction ends.
        Event event = events.findById(eventId).orElseThrow();
        List<Connection> through = chosen(connections.lockBySourceId(sourceId.get()), named);
        Map<UUID, UUID> latest = latestByConnection(eventId);
        FilterSubject subject = new FilterSubject(event.getHeaders(), event.getBody());
        List<UUID> stored = new ArrayList<>();
        for (Connection connection : through) {
            DeliveryState state =
                    ConnectionFilter.matches(connection, subject)
                            ? DeliveryState.PENDING
                            : DeliveryState.FILTERED;
            stored.add(
                    deliveries.insert(
                            new NewDelivery(
                                    eventId,
                                    connection.getId(),
                                    connection.getDestination().getId(),
                                    state,
                                    DeliveryOrigin.REPLAY,
                                    latest.get(connection.getId()))));
            metrics.entered(state, 1);
        }
        return Optional.of(stored.stream().map(this::viewOfNew).toList());
    }

    private Optional<DeliveryView> retryInTransaction(UUID deliveryId) {
        Optional<Delivery> found = deliveries.findById(deliveryId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Delivery failed = found.get();
        if (failed.getState() != DeliveryState.FAILED) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    NOT_FAILED,
                    NOT_FAILED_MESSAGE,
                    Map.of(STATE, failed.getState().name()));
        }
        UUID eventId = failed.getEvent().getId();
        if (!keepWhatDeliveriesBelongTo(
                failed.getDestination().getId(), () -> events.lockIfPresent(eventId))) {
            // Deleted since it was read, as an old event, with the delivery.
            return Optional.empty();
        }
        Optional<UUID> retry = deliveries.retry(deliveryId);
        if (retry.isPresent()) {
            metrics.entered(DeliveryState.PENDING, 1);
            return retry.map(this::viewOfNew);
        }
        // Nothing was stored. A failed delivery stays failed, so either another delivery repeats
        // it, or it is gone since it was read, with its connection.
        Optional<Delivery> repeat = deliveries.findFirstByReplayOfIdOrderByIdDesc(deliveryId);
        if (repeat.isPresent()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ALREADY_REPEATED,
                    ALREADY_REPEATED_MESSAGE,
                    Map.of(REPEATED_BY, repeat.get().getId().toString()));
        }
        return Optional.empty();
    }

    /**
     * Keeps what the retried deliveries belong to from being deleted until the calling transaction
     * ends, so that they cannot go while the retries of them are stored. This goes in the order in
     * which a deletion takes it: the sources of the connections to the destination, then the
     * events, then those connections.
     *
     * @param lockEvents locks the events of the deliveries that are retried, and says whether they
     *     are there
     * @return what {@code lockEvents} said
     */
    private boolean keepWhatDeliveriesBelongTo(UUID destinationId, BooleanSupplier lockEvents) {
        sources.lockAgainstDeletion(connections.findSourceIdsByDestinationId(destinationId));
        boolean there = lockEvents.getAsBoolean();
        connections.lockByDestinationId(destinationId);
        return there;
    }

    /**
     * The connections that a replay goes through.
     *
     * @param all every connection of the source of the event
     * @param named the ids that the request names, or {@code null} if it names none
     */
    private static List<Connection> chosen(List<Connection> all, Set<UUID> named) {
        if (named == null) {
            List<Connection> enabled = all.stream().filter(Connection::isEnabled).toList();
            if (enabled.isEmpty()) {
                throw new ApiException(
                        HttpStatus.CONFLICT, NO_ENABLED_CONNECTION, NO_ENABLED_CONNECTION_MESSAGE);
            }
            return enabled;
        }
        List<Connection> chosen =
                all.stream().filter(connection -> named.contains(connection.getId())).toList();
        if (chosen.size() < named.size()) {
            throw new InvalidInputException(CONNECTION_IDS, NOT_OF_THE_SOURCE_MESSAGE);
        }
        if (!chosen.stream().allMatch(Connection::isEnabled)) {
            throw new InvalidInputException(CONNECTION_IDS, DISABLED_MESSAGE);
        }
        return chosen;
    }

    /** The latest delivery that the event has through each connection, by the connection's id. */
    private Map<UUID, UUID> latestByConnection(UUID eventId) {
        Map<UUID, UUID> latest = new HashMap<>();
        for (Delivery delivery : deliveries.findByEventIdOrderById(eventId)) {
            // The oldest comes first, so the latest is what stays.
            latest.put(delivery.getConnection().getId(), delivery.getId());
        }
        return latest;
    }

    /**
     * The ids that a request names in {@code connectionIds}.
     *
     * @param list the JSON list of the field, or {@code null} if the request does not name any
     * @return the ids in the order of the list, or {@code null}
     */
    private static Set<UUID> named(JsonNode list) {
        if (list == null) {
            return null;
        }
        if (list.isEmpty()) {
            throw new InvalidInputException(CONNECTION_IDS, EMPTY_LIST_MESSAGE);
        }
        Set<UUID> ids = new LinkedHashSet<>();
        for (JsonNode entry : list) {
            if (!entry.isString()) {
                throw new InvalidInputException(CONNECTION_IDS, NO_IDS_MESSAGE);
            }
            UUID id;
            try {
                id = UUID.fromString(entry.stringValue());
            } catch (IllegalArgumentException e) {
                throw new InvalidInputException(CONNECTION_IDS, NO_IDS_MESSAGE);
            }
            if (!ids.add(id)) {
                throw new InvalidInputException(CONNECTION_IDS, TWICE_MESSAGE);
            }
        }
        return ids;
    }

    private static UUID destinationId(JsonFields fields) {
        String id = fields.text(DESTINATION_ID);
        if (id == null) {
            throw new InvalidInputException(DESTINATION_ID, NO_DESTINATION_MESSAGE);
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException(DESTINATION_ID, NO_SUCH_DESTINATION_MESSAGE);
        }
    }

    /** A delivery that was stored in the calling transaction, as the API shows it. */
    private DeliveryView viewOfNew(UUID id) {
        return DeliveryHistory.viewOf(deliveries.findById(id).orElseThrow(), List.of());
    }

    private static boolean isFiltered(DeliveryView delivery) {
        return delivery.state().equals(DeliveryState.FILTERED.name());
    }
}
