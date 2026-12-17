package org.postfly.events;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.postfly.common.Header;
import org.postfly.events.EventDeliveries.DeliveryCounts;
import org.postfly.events.EventDeliveries.DeliveryView;
import org.springframework.stereotype.Service;

/**
 * Reads the events that were received, for whoever wants to see what happened: a list of them, one
 * of them with its deliveries, and the body of one. Nothing here changes an event.
 *
 * <p>Each of these reads asks the database several times, one question after the other. No
 * transaction spans them: a read holds one database connection at a time, and what it shows may be
 * a moment apart. An event that is deleted in that moment is left out of what is shown.
 */
@Service
public class EventService {

    /** What a request is answered that names an event that there is not. */
    public static final String NO_SUCH_EVENT_MESSAGE = "There is no event with this id.";

    /** What a search must look like to be the id of an event. */
    private static final Pattern ID =
            Pattern.compile(
                    "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
                    Pattern.CASE_INSENSITIVE);

    private final EventRepository events;
    private final EventDeliveries deliveries;

    EventService(EventRepository events, EventDeliveries deliveries) {
        this.events = events;
        this.deliveries = deliveries;
    }

    /**
     * Which events a list is asked for. Every limit can be {@code null}, and then it does not
     * limit.
     *
     * @param sourceId the events of this source
     * @param state the events that have a delivery in this state, one of {@link
     *     EventDeliveries#states()}
     * @param from the events that were received at this moment or later
     * @param to the events that were received before this moment
     * @param search the events with this id or dedupe key, or with a header of exactly this value
     * @param after the events that come after this place in the list, or {@code null} for the start
     *     of the list
     * @param limit how many events at most
     */
    public record Query(
            UUID sourceId,
            String state,
            Instant from,
            Instant to,
            String search,
            EventCursor after,
            int limit) {}

    /**
     * An event in a list.
     *
     * @param deliveries how many deliveries it has, by their states
     */
    public record Listed(EventSummary event, DeliveryCounts deliveries) {}

    /**
     * One page of a list of events.
     *
     * @param events the events, the newest first
     * @param next where the next page starts, or {@code null} if this is the last one
     */
    public record Page(List<Listed> events, EventCursor next) {}

    /**
     * An event with what became of it.
     *
     * @param headers every request header, in the order and case it was sent
     * @param deliveries the deliveries with their attempts, the oldest first
     */
    public record Detail(EventSummary event, List<Header> headers, List<DeliveryView> deliveries) {}

    /** The events that the query asks for, the newest first, and no more than its limit. */
    public Page page(Query query) {
        EventCursor after = query.after();
        String search = query.search();
        // One more than asked for, to know whether there is a next page.
        List<EventPlace> places =
                events.findPage(
                        query.sourceId(),
                        query.from(),
                        query.to(),
                        query.state(),
                        search,
                        search != null && ID.matcher(search).matches()
                                ? UUID.fromString(search)
                                : null,
                        after == null ? null : after.receivedAt(),
                        after == null ? null : after.id(),
                        query.limit() + 1);
        boolean more = places.size() > query.limit();
        List<EventPlace> shown = more ? places.subList(0, query.limit()) : places;
        if (shown.isEmpty()) {
            return new Page(List.of(), null);
        }
        List<UUID> ids = shown.stream().map(EventPlace::getId).toList();
        Map<UUID, EventSummary> found =
                events.findSummaries(ids).stream()
                        .collect(Collectors.toMap(EventSummary::id, Function.identity()));
        Map<UUID, DeliveryCounts> counts = deliveries.countsOf(ids);
        List<Listed> listed = new ArrayList<>();
        for (UUID id : ids) {
            EventSummary event = found.get(id);
            // Not there if it was deleted since its place was read.
            if (event != null) {
                listed.add(new Listed(event, counts.getOrDefault(id, DeliveryCounts.NONE)));
            }
        }
        // By the place and not by what was found there: the next page starts behind this one
        // also when its last event is gone by now.
        EventPlace last = shown.getLast();
        return new Page(
                List.copyOf(listed),
                more ? new EventCursor(last.getReceivedAt(), last.getId()) : null);
    }

    /**
     * @return the event with its headers and its deliveries, or empty if there is no event with
     *     this id
     */
    public Optional<Detail> find(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        Optional<EventSummary> event = events.findSummaries(List.of(id)).stream().findFirst();
        if (event.isEmpty()) {
            return Optional.empty();
        }
        // Empty if the event was deleted since the line above. Then there is no event to show.
        return events.findHeaders(id)
                .map(headers -> new Detail(event.get(), headers.headers(), deliveries.of(id)));
    }

    /**
     * @return the body of the event, or empty if there is no event with this id
     */
    public Optional<EventBody> body(UUID id) {
        return Optional.ofNullable(id).flatMap(events::findBody);
    }
}
