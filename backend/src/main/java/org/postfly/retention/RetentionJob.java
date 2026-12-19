package org.postfly.retention;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.postfly.common.Faults;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Deletes the events that are older than the settings keep them, every day at the time that they
 * name, in UTC.
 *
 * <p>Each instance that sends deliveries does this at that time. Instances that do it at the same
 * moment share the work: each one leaves alone the events that another one deletes. An instance
 * that is not running at that time deletes nothing that day; the next day it deletes all that is
 * old by then.
 *
 * <p>A stopping job deletes no further batch, and waits for the one that it is deleting.
 */
public class RetentionJob implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

    private final Retention retention;
    private final RetentionSettings settings;
    private final Clock clock;
    private final Duration shutdownWait;

    private volatile boolean running;
    private volatile Thread thread;

    /**
     * @param shutdownWait how long a stopping job waits for the batch that it is deleting
     */
    RetentionJob(
            Retention retention, RetentionSettings settings, Clock clock, Duration shutdownWait) {
        this.retention = retention;
        this.settings = settings;
        this.clock = clock;
        this.shutdownWait = shutdownWait;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = Thread.ofVirtual().name("postfly-retention").start(this::deleteEveryDay);
        log.info(
                "Deleting old events: those older than {} days, every day at {} UTC",
                settings.days(),
                settings.time());
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        LockSupport.unpark(thread);
        try {
            if (!thread.join(shutdownWait)) {
                log.warn(
                        "Stopped waiting for the deletion of old events after {} ms. The batch"
                                + " that it is deleting is deleted, or left for the next day.",
                        shutdownWait.toMillis());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** The settings that the job goes by. */
    RetentionSettings settings() {
        return settings;
    }

    /** The first moment after {@code now} at which the job deletes old events. */
    Instant nextRun(Instant now) {
        ZonedDateTime today = now.atZone(ZoneOffset.UTC);
        ZonedDateTime run = today.with(settings.time()).withSecond(0).withNano(0);
        return (run.isAfter(today) ? run : run.plusDays(1)).toInstant();
    }

    /**
     * Deletes the events that are older than the settings keep them.
     *
     * @param goOn asked before each batch whether to delete another one
     * @return how many events were deleted, or -1 if the database failed
     */
    long deleteOldEvents(BooleanSupplier goOn) {
        Instant before = clock.instant().minus(Duration.ofDays(settings.days()));
        try {
            long deleted = retention.deleteReceivedBefore(before, goOn);
            log.info(
                    "Deleted {} events that are older than {} days, with their deliveries",
                    deleted,
                    settings.days());
            return deleted;
        } catch (RuntimeException e) {
            String message =
                    "Old events could not be deleted. Postfly tries again tomorrow at {} UTC.";
            if (Faults.isOfTheDatabase(e)) {
                log.error(message + " The database failed: {}", settings.time(), Faults.kind(e));
            } else {
                log.error(message, settings.time(), e);
            }
            return -1;
        }
    }

    private void deleteEveryDay() {
        while (running) {
            Instant next = nextRun(clock.instant());
            waitUntil(next);
            if (running) {
                deleteOldEvents(() -> running);
            }
        }
    }

    /** Returns at the moment, or earlier when the job is stopped. */
    private void waitUntil(Instant moment) {
        while (running) {
            long nanos = Duration.between(clock.instant(), moment).toNanos();
            if (nanos <= 0) {
                return;
            }
            LockSupport.parkNanos(this, nanos);
        }
    }
}
