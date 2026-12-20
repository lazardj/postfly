package org.postfly.delivery;

import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import org.postfly.common.InvalidInputException;
import org.postfly.connections.Connection;
import org.postfly.connections.RetryPolicy;
import org.postfly.logging.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Makes one attempt of a claimed delivery: sends it, decides what the result means for the
 * delivery, and stores both.
 *
 * <p>Nothing here runs in a transaction while the request is under way. The delivery is read in a
 * short transaction before, and the result is stored in another one after.
 */
@Component
public class AttemptRunner {

    private static final Logger log = LoggerFactory.getLogger(AttemptRunner.class);

    private final DeliveryRepository deliveries;
    private final DeliverySender sender;
    private final AttemptRecorder recorder;
    private final DeliveryMetrics metrics;
    private final Clock clock;
    private final DoubleSupplier roll;

    @Autowired
    AttemptRunner(
            DeliveryRepository deliveries,
            DeliverySender sender,
            AttemptRecorder recorder,
            DeliveryMetrics metrics,
            Clock clock) {
        this(
                deliveries,
                sender,
                recorder,
                metrics,
                clock,
                () -> ThreadLocalRandom.current().nextDouble());
    }

    /**
     * @param roll gives a random number from 0 to 1, 1 not included, that places a wait within the
     *     jitter of the retry policy
     */
    AttemptRunner(
            DeliveryRepository deliveries,
            DeliverySender sender,
            AttemptRecorder recorder,
            DeliveryMetrics metrics,
            Clock clock,
            DoubleSupplier roll) {
        this.deliveries = deliveries;
        this.sender = sender;
        this.recorder = recorder;
        this.metrics = metrics;
        this.clock = clock;
        this.roll = roll;
    }

    /**
     * @param claimed the delivery as the claim returned it
     */
    public void run(Delivery claimed) {
        Optional<Delivery> found =
                deliveries.findClaimed(claimed.getId(), claimed.getAttemptCount());
        if (found.isEmpty()) {
            // Deleted, or the claim ran out and the delivery is in the queue again. Sending it
            // now could send it twice at the same time.
            log.info(
                    "Delivery {} is not sent, because the claim for attempt {} is no longer held",
                    claimed.getId(),
                    claimed.getAttemptCount());
            return;
        }
        Delivery delivery = found.get();
        // The worker has put the other ids. The source is known once the event is loaded.
        LogContext.source(delivery.getEvent().getSource().getId());
        AttemptResult result =
                sender.send(delivery, delivery.getEvent(), delivery.getDestination());
        metrics.attemptTook(result);
        DeliveryOutcome outcome =
                RetryRules.decide(
                        result,
                        delivery.getAttemptCount(),
                        retryPolicy(delivery.getConnection()),
                        clock.instant(),
                        roll.getAsDouble());
        AttemptRecorder.Recording recording = recorder.record(delivery, result, outcome);
        if (recording == AttemptRecorder.Recording.STORED) {
            metrics.entered(stateAfter(outcome), 1);
        }
        if (recording == AttemptRecorder.Recording.CLAIM_LOST) {
            log.warn(
                    "Attempt {} of delivery {} ended after its claim had run out, so the"
                            + " delivery may be sent once more than it had to be",
                    delivery.getAttemptCount(),
                    delivery.getId());
        }
        log.debug(
                "Delivery {}, attempt {}: {}, {}",
                delivery.getId(),
                delivery.getAttemptCount(),
                result,
                outcome);
    }

    private static DeliveryState stateAfter(DeliveryOutcome outcome) {
        return switch (outcome) {
            case DeliveryOutcome.Succeeded _ -> DeliveryState.SUCCEEDED;
            case DeliveryOutcome.Retry _ -> DeliveryState.RETRYING;
            case DeliveryOutcome.Failed _ -> DeliveryState.FAILED;
        };
    }

    private static RetryPolicy retryPolicy(Connection connection) {
        try {
            return RetryPolicy.parse(connection.getRetryPolicy());
        } catch (InvalidInputException e) {
            // A policy is checked when a connection is saved, so this one got into the database
            // some other way. The delivery goes on, by the policy that a connection starts with.
            log.warn(
                    "Connection {} has a retry policy that cannot be used, so the default one"
                            + " applies: {}",
                    connection.getId(),
                    e.getMessage());
            return RetryPolicy.DEFAULT;
        }
    }
}
