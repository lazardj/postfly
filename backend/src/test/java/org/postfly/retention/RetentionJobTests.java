package org.postfly.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;

/** The job that deletes old events every day, with a deletion that only notes what it is asked. */
@ExtendWith(OutputCaptureExtension.class)
class RetentionJobTests {

    private static final RetentionSettings AT_THREE = new RetentionSettings(30, LocalTime.of(3, 0));
    private static final Instant NOW = Instant.parse("2026-12-19T10:15:30Z");
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    // When it deletes

    @Test
    void nextRunIsAtTheTimeOfTodayWhileThatIsAhead() {
        RetentionJob job = job(AT_THREE, Clock.systemUTC());

        assertThat(job.nextRun(Instant.parse("2026-12-19T02:59:59.999Z")))
                .isEqualTo(Instant.parse("2026-12-19T03:00:00Z"));
        assertThat(job.nextRun(Instant.parse("2026-12-19T00:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-19T03:00:00Z"));
    }

    @Test
    void nextRunIsAtTheTimeOfTomorrowOnceThatOfTodayHasCome() {
        RetentionJob job = job(AT_THREE, Clock.systemUTC());

        assertThat(job.nextRun(Instant.parse("2026-12-19T03:00:00Z")))
                .isEqualTo(Instant.parse("2026-12-20T03:00:00Z"));
        assertThat(job.nextRun(Instant.parse("2026-12-19T03:00:00.001Z")))
                .isEqualTo(Instant.parse("2026-12-20T03:00:00Z"));
        assertThat(job.nextRun(Instant.parse("2026-12-31T23:59:59Z")))
                .isEqualTo(Instant.parse("2027-01-01T03:00:00Z"));
    }

    @Test
    void timeOfTheSettingsIsInUtc() {
        RetentionJob job = job(new RetentionSettings(30, LocalTime.of(23, 45)), Clock.systemUTC());

        assertThat(job.nextRun(Instant.parse("2026-03-29T00:30:00Z")))
                .as("whatever the clocks of a country do that night")
                .isEqualTo(Instant.parse("2026-03-29T23:45:00Z"));
        assertThat(job.nextRun(Instant.parse("2026-12-31T23:45:00Z")))
                .isEqualTo(Instant.parse("2027-01-01T23:45:00Z"));
    }

    // What it deletes

    @Test
    void eventsOlderThanTheDaysOfTheSettingsAreDeleted(CapturedOutput output) {
        Noted deletion = new Noted();
        RetentionJob job = job(deletion, AT_THREE, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(job.deleteOldEvents(() -> true)).isEqualTo(7);

        assertThat(deletion.asked).containsExactly(NOW.minus(Duration.ofDays(30)));
        assertThat(output.getOut())
                .contains("Deleted 7 events that are older than 30 days, with their deliveries");
    }

    /** The text of a database error can hold the values of a row, which stay out of the log. */
    @Test
    void failureOfTheDatabaseIsLoggedByItsKindAndTriedAgainTheNextDay(CapturedOutput output) {
        Noted deletion = new Noted();
        deletion.failure =
                new DataAccessResourceFailureException(
                        "row of acme-secret-orders could not be read");
        RetentionJob job = job(deletion, AT_THREE, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(job.deleteOldEvents(() -> true)).isEqualTo(-1);

        assertThat(output.getOut())
                .contains(
                        "Old events could not be deleted. Postfly tries again tomorrow at 03:00"
                                + " UTC. The database failed: DataAccessResourceFailureException")
                .doesNotContain("acme-secret-orders")
                .doesNotContain("Deleted");
    }

    @Test
    void otherFailureIsLoggedWithWhatHappened(CapturedOutput output) {
        Noted deletion = new Noted();
        deletion.failure = new IllegalStateException("a bug of Postfly");
        RetentionJob job = job(deletion, AT_THREE, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(job.deleteOldEvents(() -> true)).isEqualTo(-1);

        assertThat(output.getOut())
                .contains("Old events could not be deleted. Postfly tries again tomorrow")
                .contains("IllegalStateException: a bug of Postfly");
    }

    // Running with the application

    @Test
    void runningJobDeletesWhenTheTimeHasCome(CapturedOutput output) throws Exception {
        Noted deletion = new Noted();
        Instant threeOClock = Instant.parse("2026-12-19T03:00:00Z");
        RetentionJob job = job(deletion, AT_THREE, runningFrom(threeOClock.minusMillis(300)));

        job.start();
        try {
            assertThat(deletion.started.await(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isTrue();
        } finally {
            job.stop();
        }

        assertThat(deletion.asked)
                .singleElement()
                .satisfies(before ->
                        assertThat(before)
                                .isCloseTo(
                                        threeOClock.minus(Duration.ofDays(30)),
                                        within(2, ChronoUnit.SECONDS)));
        assertThat(output.getOut())
                .contains("Deleting old events: those older than 30 days, every day at 03:00 UTC");
    }

    @Test
    void stoppingIsNotHeldUpByTheWaitForTheTime() throws Exception {
        Noted deletion = new Noted();
        // It reads the clock for the next run, and again as it starts to wait for it, hours away.
        CountDownLatch waits = new CountDownLatch(2);
        RetentionJob job = job(deletion, AT_THREE, standingAt(NOW, waits::countDown));
        job.start();
        assertThat(waits.await(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(job.isRunning()).isTrue();

        long started = System.nanoTime();
        job.stop();

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(job.isRunning()).isFalse();
        assertThat(deletion.asked).isEmpty();
    }

    /** It deletes no further batch, and the batch that it is deleting is not cut off. */
    @Test
    void stoppingWaitsForTheBatchThatIsBeingDeleted() throws Exception {
        Noted deletion = new Noted();
        deletion.batchesUntilStopped = true;
        RetentionJob job =
                job(deletion, AT_THREE, runningFrom(Instant.parse("2026-12-19T02:59:59.900Z")));
        job.start();
        assertThat(deletion.started.await(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isTrue();

        job.stop();

        assertThat(deletion.finished).as("the batch was waited for").isTrue();
        assertThat(job.isRunning()).isFalse();
    }

    @Test
    void stoppingGivesUpWaitingAfterTheTimeToShutDown(CapturedOutput output) throws Exception {
        Noted deletion = new Noted();
        deletion.hangs = new CountDownLatch(1);
        RetentionJob job =
                new RetentionJob(
                        deletion,
                        AT_THREE,
                        runningFrom(Instant.parse("2026-12-19T02:59:59.900Z")),
                        Duration.ofMillis(200));
        job.start();
        assertThat(deletion.started.await(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isTrue();

        long started = System.nanoTime();
        job.stop();
        Duration waited = Duration.ofNanos(System.nanoTime() - started);
        deletion.hangs.countDown();

        assertThat(waited).isBetween(Duration.ofMillis(150), Duration.ofSeconds(5));
        assertThat(output.getOut())
                .contains("Stopped waiting for the deletion of old events after 200 ms");
        // The batch goes on without the job. Its line is waited for here: written between two
        // tests, it would be in the output of every later test of the class.
        awaitOut(output, "Deleted 7 events");
    }

    // Helpers

    private static RetentionJob job(RetentionSettings settings, Clock clock) {
        return job(new Noted(), settings, clock);
    }

    private static RetentionJob job(Retention deletion, RetentionSettings settings, Clock clock) {
        return new RetentionJob(deletion, settings, clock, PATIENCE);
    }

    /** Waits until the output has the text, which another thread writes. */
    private static void awaitOut(CapturedOutput output, String text) throws InterruptedException {
        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (!output.getOut().contains(text) && System.nanoTime() - deadline < 0) {
            Thread.sleep(10);
        }
        assertThat(output.getOut()).contains(text);
    }

    /** A clock that goes on from that moment, as time passes. */
    /** A clock that stands still at the moment, and runs {@code onRead} each time it is read. */
    private static Clock standingAt(Instant moment, Runnable onRead) {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                onRead.run();
                return moment;
            }
        };
    }

    private static Clock runningFrom(Instant start) {
        long startedAt = System.nanoTime();
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return start.plusNanos(System.nanoTime() - startedAt);
            }
        };
    }

    /** A deletion that notes the moments it is asked for and deletes nothing. */
    private static final class Noted extends Retention {

        final List<Instant> asked = new CopyOnWriteArrayList<>();
        final CountDownLatch started = new CountDownLatch(1);
        volatile RuntimeException failure;
        volatile boolean batchesUntilStopped;
        volatile CountDownLatch hangs;
        volatile boolean finished;

        Noted() {
            super(null, null, null, null);
        }

        @Override
        public long deleteReceivedBefore(Instant before, BooleanSupplier goOn) {
            asked.add(before);
            started.countDown();
            if (failure != null) {
                throw failure;
            }
            try {
                while (batchesUntilStopped && goOn.getAsBoolean()) {
                    Thread.sleep(10);
                }
                if (hangs != null) {
                    hangs.await();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished = true;
            return 7;
        }
    }
}
