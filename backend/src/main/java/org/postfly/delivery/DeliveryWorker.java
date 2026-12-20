package org.postfly.delivery;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.postfly.common.Faults;
import org.postfly.logging.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Takes the deliveries that are due off the queue and has each one attempted, many at the same
 * time.
 *
 * <p>One thread looks at the queue. It claims as many deliveries as there is room for, in this
 * instance as a whole and at each destination, and starts a virtual thread for each of them. Then
 * it waits until an attempt has ended, which makes room, or until the poll interval is over.
 *
 * <p>How many deliveries are in flight to a destination is counted here, in memory. So the limit of
 * a destination holds for each instance of Postfly on its own.
 *
 * <p>A stopping worker claims nothing more and waits for the attempts that are under way. What is
 * not done in time is left alone: its claim runs out, and the delivery is put back in the queue.
 *
 * <p>Putting back is the work of the same thread. Every half a minute it looks for deliveries whose
 * claim has run out, whichever instance of Postfly claimed them, and makes them due again.
 */
public class DeliveryWorker implements SmartLifecycle {

    /**
     * The time a claim lasts on top of the timeout of its destination. Within it the worker has to
     * start the attempt and store the result.
     */
    static final Duration LEASE_MARGIN = Duration.ofSeconds(30);

    /** How often the worker looks for deliveries whose claim has run out. */
    static final Duration PUT_BACK_INTERVAL = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryRepository deliveries;
    private final DeliveryMetrics metrics;
    private final Consumer<Delivery> attempt;
    private final WorkerSettings settings;
    private final Duration putBackInterval;

    /** How many deliveries are in flight to each destination that has any. */
    private final Map<UUID, Integer> inFlight = new ConcurrentHashMap<>();

    private final AtomicInteger inFlightInAll = new AtomicInteger();

    private volatile boolean running;
    private volatile boolean gaveUpWaiting;
    private volatile Thread queueThread;
    private volatile ExecutorService attempts;

    /**
     * @param attempt makes one attempt of a claimed delivery and stores what it came to, as {@link
     *     AttemptRunner#run} does
     */
    public DeliveryWorker(
            DeliveryRepository deliveries,
            DeliveryMetrics metrics,
            Consumer<Delivery> attempt,
            WorkerSettings settings) {
        this(deliveries, metrics, attempt, settings, PUT_BACK_INTERVAL);
    }

    /**
     * @param putBackInterval how often the worker looks for deliveries whose claim has run out
     */
    DeliveryWorker(
            DeliveryRepository deliveries,
            DeliveryMetrics metrics,
            Consumer<Delivery> attempt,
            WorkerSettings settings,
            Duration putBackInterval) {
        this.deliveries = deliveries;
        this.metrics = metrics;
        this.attempt = attempt;
        this.settings = settings;
        this.putBackInterval = putBackInterval;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        gaveUpWaiting = false;
        attempts =
                Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name("postfly-delivery-", 0).factory());
        queueThread =
                Thread.ofPlatform()
                        .daemon()
                        .name("postfly-delivery-worker")
                        .start(this::watchTheQueue);
        log.info(
                "Sending deliveries: up to {} at once, and the queue is checked every {} ms",
                settings.concurrency(),
                settings.pollInterval().toMillis());
    }

    /**
     * Stops claiming, and returns when the attempts that are under way have ended and are stored,
     * or when the time to wait for them is over.
     */
    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        LockSupport.unpark(queueThread);
        long deadline = System.nanoTime() + settings.shutdownWait().toNanos();
        boolean done = false;
        try {
            // First the thread that claims, so that nothing is started after the waiting.
            if (queueThread.join(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())))) {
                attempts.shutdown();
                done =
                        attempts.awaitTermination(
                                deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!done) {
            gaveUpWaiting = true;
            attempts.shutdown();
            log.warn(
                    "Stopped waiting for the delivery worker after {} ms. {} deliveries are still"
                            + " being sent, and each of them is put back in the queue when its"
                            + " claim has run out.",
                    settings.shutdownWait().toMillis(),
                    inFlightInAll.get());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** How many deliveries are being attempted right now. */
    int inFlight() {
        return inFlightInAll.get();
    }

    WorkerSettings settings() {
        return settings;
    }

    private void watchTheQueue() {
        boolean failing = false;
        // At the first look, for what an instance left behind that was stopped or has failed.
        long putBackDue = System.nanoTime();
        while (running) {
            try {
                if (System.nanoTime() - putBackDue >= 0) {
                    // Set first. After a fault here, the next try is due when the interval is
                    // over, and the looks at the queue in between claim as always.
                    putBackDue = System.nanoTime() + putBackInterval.toNanos();
                    putBackWhatWasAbandoned();
                }
                claimAndStart();
                if (failing) {
                    failing = false;
                    log.info("The delivery queue can be read again");
                }
            } catch (RuntimeException e) {
                // Logged once, not at every look at a queue that stays out of reach.
                if (!failing) {
                    failing = true;
                    logQueueFault(e);
                }
            }
            // Until an attempt ends, which makes room, or the interval is over, or it is time to
            // look for abandoned deliveries. An attempt that ended in the meantime has left its
            // wake-up behind, and this returns at once.
            long untilPutBack = putBackDue - System.nanoTime();
            LockSupport.parkNanos(this, Math.min(settings.pollInterval().toNanos(), untilPutBack));
            // Nothing interrupts this thread. If something does, waiting must still wait.
            Thread.interrupted();
        }
    }

    private void putBackWhatWasAbandoned() {
        int putBack = deliveries.putBackAbandoned();
        metrics.entered(DeliveryState.RETRYING, putBack);
        if (putBack > 0) {
            log.warn(
                    "Deliveries put back in the queue: {}. Their attempts were cut off when"
                            + " Postfly stopped or failed, and their claims have run out. Each of"
                            + " them is sent again, so its destination may get it twice.",
                    putBack);
        }
    }

    private void claimAndStart() {
        int room = settings.concurrency() - inFlightInAll.get();
        if (room <= 0) {
            return;
        }
        List<Delivery> claimed = deliveries.claimDue(room, LEASE_MARGIN, inFlight);
        metrics.entered(DeliveryState.IN_FLIGHT, claimed.size());
        for (Delivery delivery : claimed) {
            start(delivery);
        }
    }

    private void start(Delivery claimed) {
        UUID destinationId = claimed.getDestination().getId();
        inFlight.merge(destinationId, 1, Integer::sum);
        inFlightInAll.incrementAndGet();
        try {
            attempts.execute(() -> attempt(claimed, destinationId));
        } catch (RejectedExecutionException e) {
            // Only after stop() has given up waiting for a claim that hung. The delivery stays
            // claimed and is put back in the queue when the claim has run out.
            ended(destinationId);
        }
    }

    private void attempt(Delivery claimed, UUID destinationId) {
        // For the lines of the attempt, the fault too. The attempt has a thread of its own, and the
        // ids go with it.
        LogContext.delivery(claimed.getId());
        LogContext.event(claimed.getEvent().getId());
        LogContext.destination(destinationId);
        try {
            attempt.accept(claimed);
        } catch (RuntimeException e) {
            logAttemptFault(claimed, e);
        } finally {
            ended(destinationId);
        }
    }

    private void ended(UUID destinationId) {
        inFlight.computeIfPresent(destinationId, (id, count) -> count > 1 ? count - 1 : null);
        inFlightInAll.decrementAndGet();
        LockSupport.unpark(queueThread);
    }

    private void logQueueFault(RuntimeException e) {
        String message =
                "The delivery queue could not be read. Nothing is sent until it can be. Postfly"
                        + " tries again every {} ms.";
        long interval = settings.pollInterval().toMillis();
        if (Faults.isOfTheDatabase(e)) {
            log.error(message + " The database failed: {}", interval, Faults.kind(e));
        } else {
            log.error(message, interval, e);
        }
    }

    private void logAttemptFault(Delivery claimed, RuntimeException e) {
        if (gaveUpWaiting) {
            // Postfly is shutting down, and what the attempt needs is going away under it.
            return;
        }
        String message =
                "Attempt {} of delivery {} was not completed. The delivery is put back in the"
                        + " queue when its claim has run out.";
        if (Faults.isOfTheDatabase(e)) {
            log.error(
                    message + " The database failed: {}",
                    claimed.getAttemptCount(),
                    claimed.getId(),
                    Faults.kind(e));
        } else {
            log.error(message, claimed.getAttemptCount(), claimed.getId(), e);
        }
    }
}
