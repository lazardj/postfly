package org.postfly.delivery;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.postfly.common.RedactedHeaders;
import org.postfly.events.EventDeliveries;
import org.springframework.stereotype.Component;

/**
 * What became of events, for the API that shows them: the deliveries of an event with their
 * attempts, and how many deliveries events have.
 *
 * <p>Nothing here changes a delivery. Each method asks the database once or twice, one question
 * after the other and with no transaction around them, so that a read holds one database connection
 * at a time. A delivery can get an attempt between the two questions: what is shown is then a
 * moment apart, and right again at the next read.
 */
@Component
class DeliveryHistory implements EventDeliveries {

    private static final List<String> STATES =
            Arrays.stream(DeliveryState.values()).map(Enum::name).toList();

    private final DeliveryRepository deliveries;
    private final DeliveryAttemptRepository attempts;
    private final RedactedHeaders redacted;

    DeliveryHistory(
            DeliveryRepository deliveries,
            DeliveryAttemptRepository attempts,
            RedactedHeaders redacted) {
        this.deliveries = deliveries;
        this.attempts = attempts;
        this.redacted = redacted;
    }

    @Override
    public List<String> states() {
        return STATES;
    }

    @Override
    public Map<UUID, DeliveryCounts> countsOf(Collection<UUID> eventIds) {
        if (eventIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Map<DeliveryState, Long>> byEvent = new HashMap<>();
        for (StateCount row : deliveries.countByEventAndState(eventIds)) {
            byEvent.computeIfAbsent(row.eventId(), id -> new EnumMap<>(DeliveryState.class))
                    .merge(row.state(), row.count(), Long::sum);
        }
        Map<UUID, DeliveryCounts> counts = new HashMap<>();
        byEvent.forEach((eventId, byState) -> counts.put(eventId, countsOf(byState)));
        return Map.copyOf(counts);
    }

    @Override
    public List<DeliveryView> of(UUID eventId) {
        List<Delivery> found = deliveries.findByEventIdOrderById(eventId);
        if (found.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<AttemptView>> attemptsOf = new HashMap<>();
        for (DeliveryAttempt attempt :
                attempts.findByDeliveryIds(found.stream().map(Delivery::getId).toList())) {
            // The id is there without loading the delivery.
            attemptsOf
                    .computeIfAbsent(attempt.getDelivery().getId(), id -> new ArrayList<>())
                    .add(viewOf(attempt));
        }
        return found.stream()
                .map(delivery ->
                        viewOf(
                                delivery,
                                List.copyOf(attemptsOf.getOrDefault(delivery.getId(), List.of()))))
                .toList();
    }

    private static DeliveryCounts countsOf(Map<DeliveryState, Long> byState) {
        return new DeliveryCounts(
                byState.values().stream().mapToLong(Long::longValue).sum(),
                byState.getOrDefault(DeliveryState.PENDING, 0L),
                byState.getOrDefault(DeliveryState.IN_FLIGHT, 0L),
                byState.getOrDefault(DeliveryState.RETRYING, 0L),
                byState.getOrDefault(DeliveryState.SUCCEEDED, 0L),
                byState.getOrDefault(DeliveryState.FAILED, 0L),
                byState.getOrDefault(DeliveryState.FILTERED, 0L));
    }

    /**
     * The delivery as the API shows it.
     *
     * @param attempts its attempts in that form, the first one first
     */
    static DeliveryView viewOf(Delivery delivery, List<AttemptView> attempts) {
        Delivery repeated = delivery.getReplayOf();
        return new DeliveryView(
                delivery.getId(),
                // The ids are there without loading the connection, the destination and the
                // delivery that is repeated.
                delivery.getConnection().getId(),
                delivery.getDestination().getId(),
                delivery.getState().name(),
                delivery.getOrigin().dbValue(),
                repeated == null ? null : repeated.getId(),
                delivery.getAttemptCount(),
                delivery.getNextAttemptAt(),
                delivery.getLastStatus(),
                delivery.getLastError(),
                delivery.getCreatedAt(),
                delivery.getUpdatedAt(),
                attempts);
    }

    private AttemptView viewOf(DeliveryAttempt attempt) {
        return new AttemptView(
                attempt.getId(),
                attempt.getAttemptNumber(),
                attempt.getAttemptedAt(),
                attempt.getStatusCode(),
                attempt.getDurationMs(),
                redacted.shown(attempt.getResponseHeaders()),
                attempt.getResponseSnippet(),
                attempt.getError());
    }
}
