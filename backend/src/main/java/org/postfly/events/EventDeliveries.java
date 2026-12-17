package org.postfly.events;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.postfly.common.RedactedHeaders.HeaderView;

/**
 * What became of events: their deliveries and the attempts of those.
 *
 * <p>The deliveries know their events, and not the other way round. So that showing an event does
 * not make {@code events} depend on {@code delivery}, the code that has the deliveries implements
 * this, and gives them in the form that the API answers with.
 */
public interface EventDeliveries {

    /**
     * The names that the OpenAPI document has the states and the origins of a delivery under. The
     * code that has the deliveries says which ones there are.
     */
    String STATE_SCHEMA = "DeliveryState";

    String ORIGIN_SCHEMA = "DeliveryOrigin";

    /**
     * The states that a delivery can be in, as the API names them, in the order of a delivery's
     * life.
     */
    List<String> states();

    /**
     * How many deliveries each of the events has, by their states.
     *
     * @return the counts by the id of the event. An event without a delivery is not in it.
     */
    Map<UUID, DeliveryCounts> countsOf(Collection<UUID> eventIds);

    /** The deliveries of an event with their attempts, the oldest first. */
    List<DeliveryView> of(UUID eventId);

    /**
     * How many deliveries an event has, in all and by their states.
     *
     * @param total all of them, also the ones that were filtered and the ones that repeat another
     */
    record DeliveryCounts(
            long total,
            long pending,
            long inFlight,
            long retrying,
            long succeeded,
            long failed,
            long filtered) {

        /** The counts of an event that has no delivery. */
        public static final DeliveryCounts NONE = new DeliveryCounts(0, 0, 0, 0, 0, 0, 0);
    }

    /**
     * A delivery as the API shows it.
     *
     * @param state one of {@link #states()}
     * @param origin why the delivery exists: {@code ingest}, {@code replay} or {@code manual_retry}
     * @param replayOf the id of the delivery that this one repeats, or {@code null}
     * @param attemptCount how many attempts were started
     * @param nextAttemptAt when the next attempt is due, while the delivery waits for one
     * @param lastStatus the HTTP status that the latest attempt got, or {@code null}
     * @param lastError what went wrong in the latest attempt, or {@code null}
     * @param attempts the attempts, the first one first
     */
    record DeliveryView(
            UUID id,
            UUID connectionId,
            UUID destinationId,
            @Schema(ref = STATE_SCHEMA) String state,
            @Schema(ref = ORIGIN_SCHEMA) String origin,
            @Nullable UUID replayOf,
            int attemptCount,
            @Nullable Instant nextAttemptAt,
            @Nullable Integer lastStatus,
            @Nullable String lastError,
            Instant createdAt,
            Instant updatedAt,
            List<AttemptView> attempts) {}

    /**
     * One attempt of a delivery as the API shows it.
     *
     * @param statusCode the HTTP status of the answer, or {@code null} if there was none
     * @param durationMs how long the attempt took, or {@code null} if no request was sent
     * @param responseHeaders the headers of the answer, or {@code null} if there was none
     * @param responseSnippet the start of the answer's body, or {@code null}
     * @param error what went wrong when it was not a plain HTTP status, or {@code null}
     */
    record AttemptView(
            UUID id,
            int attemptNumber,
            Instant attemptedAt,
            @Nullable Integer statusCode,
            @Nullable Integer durationMs,
            @Nullable List<HeaderView> responseHeaders,
            @Nullable String responseSnippet,
            @Nullable String error) {}
}
