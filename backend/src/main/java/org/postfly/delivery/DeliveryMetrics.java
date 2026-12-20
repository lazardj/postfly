package org.postfly.delivery;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.postfly.destinations.DestinationService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The metrics of the deliveries:
 *
 * <ul>
 *   <li>{@code postfly.deliveries}, a counter by {@code state}: how many deliveries entered each
 *       state at this instance. It is there for every state from the start, at 0.
 *   <li>{@code postfly.delivery.duration}, a histogram: how long the attempts took that reached out
 *       to their destination, until the answer or the error.
 *   <li>{@code postfly.queue.due} and {@code postfly.queue.oldest.due}, in seconds: how many
 *       deliveries are due, and for how long the one that has waited the longest has been due. They
 *       are asked of the database when they are read and never kept, so every instance shows the
 *       whole queue. One that cannot be read is NaN.
 * </ul>
 */
@Component
public class DeliveryMetrics {

    /**
     * The upper bounds of the buckets of the histogram. The last one is the longest timeout that a
     * destination can have: only an attempt that ran into that timeout takes longer.
     */
    static final List<Duration> BUCKETS =
            Stream.of(
                            5,
                            10,
                            25,
                            50,
                            100,
                            250,
                            500,
                            1_000,
                            2_500,
                            5_000,
                            10_000,
                            30_000,
                            DestinationService.TIMEOUT_MS_MAX)
                    .map(Duration::ofMillis)
                    .toList();

    private final Map<DeliveryState, Counter> entered = new EnumMap<>(DeliveryState.class);
    private final Timer duration;

    DeliveryMetrics(MeterRegistry meters, DeliveryRepository deliveries) {
        for (DeliveryState state : DeliveryState.values()) {
            entered.put(
                    state,
                    Counter.builder("postfly.deliveries")
                            .description("Deliveries that entered a state at this instance")
                            .tag("state", state.name().toLowerCase(Locale.ROOT))
                            .register(meters));
        }
        duration =
                Timer.builder("postfly.delivery.duration")
                        .description(
                                "How long the attempts that reached out to their destination took,"
                                        + " until the answer or the error")
                        .serviceLevelObjectives(BUCKETS.toArray(Duration[]::new))
                        .register(meters);
        // A gauge whose read fails is NaN: Micrometer catches the failure, and logs it once.
        Gauge.builder("postfly.queue.due", deliveries::countDue)
                .description("Deliveries that are due: waiting, with their time come")
                .register(meters);
        Gauge.builder("postfly.queue.oldest.due", deliveries::secondsDueTheLongest)
                .description("For how long the delivery that has waited the longest has been due")
                .baseUnit("seconds")
                .register(meters);
    }

    /**
     * Counts deliveries that entered a state: when the transaction that stores them commits, or at
     * once outside a transaction. Nothing is counted for one that rolls back.
     */
    public void entered(DeliveryState state, int count) {
        if (count <= 0) {
            return;
        }
        Counter counter = entered.get(state);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            counter.increment(count);
                        }
                    });
        } else {
            counter.increment(count);
        }
    }

    /** Notes how long an attempt took, if it reached out to its destination. */
    void attemptTook(AttemptResult result) {
        Integer millis =
                switch (result) {
                    case AttemptResult.Response response -> response.durationMs();
                    case AttemptResult.Failure failure -> failure.durationMs();
                };
        if (millis != null) {
            duration.record(Duration.ofMillis(millis));
        }
    }
}
