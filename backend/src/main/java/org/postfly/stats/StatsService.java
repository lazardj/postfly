package org.postfly.stats;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.delivery.WaitingCount;
import org.postfly.stats.Stats.AtDestination;
import org.postfly.stats.Stats.Failed;
import org.postfly.stats.Stats.Queue;
import org.springframework.stereotype.Service;

/**
 * Counts what the dashboard shows. Nothing is kept: every call counts anew, so the numbers are
 * right at every instance and after a restart.
 *
 * <p>A call asks the database three questions, one after the other and with no transaction around
 * them, so that it holds one database connection at a time. A delivery can move on between two of
 * them: the numbers are then a moment apart, and right again at the next call.
 *
 * <p>Each question reads the deliveries that wait, that are being sent or that failed, and no
 * others. A number that would take reading every delivery, such as how many succeeded, does not
 * belong here: this is asked for again and again while someone has the web UI open.
 */
@Service
class StatsService {

    private final DeliveryRepository deliveries;

    StatsService(DeliveryRepository deliveries) {
        this.deliveries = deliveries;
    }

    Stats now() {
        Map<DeliveryState, Long> waiting = new EnumMap<>(DeliveryState.class);
        for (WaitingCount row : deliveries.countWaitingByState()) {
            waiting.put(row.state(), row.count());
        }
        long inFlight = deliveries.countInFlight();
        List<AtDestination> failed =
                deliveries.countFailedByDestination().stream()
                        .map(row ->
                                new AtDestination(
                                        row.destinationId(),
                                        row.count(),
                                        row.firstFailedAt(),
                                        row.lastFailedAt()))
                        .toList();
        return new Stats(
                new Queue(
                        waiting.getOrDefault(DeliveryState.PENDING, 0L),
                        inFlight,
                        waiting.getOrDefault(DeliveryState.RETRYING, 0L)),
                new Failed(failed.stream().mapToLong(AtDestination::count).sum(), failed));
    }
}
