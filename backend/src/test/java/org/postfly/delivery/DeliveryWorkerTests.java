package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postfly.IntegrationTest;
import org.postfly.LogLines;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.logging.LogContext;
import org.postfly.sources.Source;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * The worker's own part: which deliveries it takes off the queue, how many it has attempted at
 * once, and how it stops. What an attempt does is not the subject here, so the tests give the
 * worker attempts of their own making. The queue is the real one, in the database, so the rows are
 * committed and cleaned up afterwards.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class DeliveryWorkerTests {

    /** Longer than anything here takes when it works. */
    private static final Duration SOON = Duration.ofSeconds(15);

    private static final Duration OFTEN = Duration.ofMillis(20);

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliveryMetrics metrics;

    @Autowired private MeterRegistry meters;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final List<DeliveryWorker> workers = new ArrayList<>();

    /** Opened when the test is over, so that no attempt of a test waits for ever. */
    private final CountDownLatch testIsOver = new CountDownLatch(1);

    @AfterEach
    void cleanUp() {
        testIsOver.countDown();
        workers.forEach(DeliveryWorker::stop);
        data.deleteEverything();
    }

    // What is attempted

    @Test
    void everyDeliveryThatIsDueIsAttemptedOnce() {
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            created.addAll(deliveriesTo(destination(5), 5));
        }
        List<UUID> attempted = new CopyOnWriteArrayList<>();
        double inFlightBefore = entered("in_flight");

        DeliveryWorker worker =
                started(
                        8,
                        OFTEN,
                        claimed -> {
                            attempted.add(claimed.getId());
                            succeed(claimed);
                        });

        await(() -> count("state = 'SUCCEEDED'") == 20, "every delivery is delivered");
        assertThat(attempted).containsExactlyInAnyOrderElementsOf(created);
        assertThat(count("attempt_count = 1")).isEqualTo(20);
        await(() -> worker.inFlight() == 0, "nothing is in flight any more");
        assertThat(entered("in_flight") - inFlightBefore).as("claimed").isEqualTo(20);
    }

    @Test
    void deliveryThatBecomesDueLaterIsFoundAtALaterLookAtTheQueue() throws Exception {
        Destination destination = destination(5);
        started(4, OFTEN, this::succeed);
        Thread.sleep(150);

        deliveriesTo(destination, 1);

        await(() -> count("state = 'SUCCEEDED'") == 1, "the delivery is delivered");
    }

    @Test
    void deliveryThatIsNotDueYetIsLeftAlone() throws Exception {
        UUID later = deliveriesTo(destination(5), 1).getFirst();
        jdbc.sql("UPDATE deliveries SET next_attempt_at = now() + interval '1 hour' WHERE id = ?")
                .param(later)
                .update();
        UUID now = deliveriesTo(destination(5), 1).getFirst();

        started(4, OFTEN, this::succeed);

        await(() -> state(now).equals("SUCCEEDED"), "the delivery that is due is delivered");
        Thread.sleep(100);
        assertThat(state(later)).isEqualTo("PENDING");
    }

    @Test
    void claimLastsForTheTimeoutOfTheDestinationAndHalfAMinuteMore() {
        deliveriesTo(destination(5), 1);
        List<Delivery> seen = new CopyOnWriteArrayList<>();

        started(
                1,
                OFTEN,
                claimed -> {
                    seen.add(claimed);
                    succeed(claimed);
                });

        await(() -> !seen.isEmpty(), "the delivery is attempted");
        Delivery claimed = seen.getFirst();
        assertThat(claimed.getState()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(claimed.getAttemptCount()).isEqualTo(1);
        assertThat(Duration.between(claimed.getUpdatedAt(), claimed.getLockedUntil()))
                .as("10 seconds for the destination and 30 for Postfly")
                .hasSeconds(40);
    }

    // How many at once

    @Test
    void instanceHasNoMoreInFlightAtOnceThanItMay() {
        deliveriesTo(destination(50), 12);
        Gauge inFlight = new Gauge();

        started(
                3,
                OFTEN,
                claimed -> {
                    inFlight.during(() -> pause(40));
                    succeed(claimed);
                });

        await(() -> count("state = 'SUCCEEDED'") == 12, "every delivery is delivered");
        assertThat(inFlight.most()).as("the room is used, and not more than that").isEqualTo(3);
    }

    @Test
    void destinationHasNoMoreInFlightAtOnceThanItMay() {
        Destination narrow = destination(2);
        Destination wide = destination(4);
        deliveriesTo(narrow, 8);
        deliveriesTo(wide, 8);
        Map<UUID, Gauge> inFlight = Map.of(narrow.getId(), new Gauge(), wide.getId(), new Gauge());

        started(
                20,
                OFTEN,
                claimed -> {
                    inFlight.get(claimed.getDestination().getId()).during(() -> pause(40));
                    succeed(claimed);
                });

        await(() -> count("state = 'SUCCEEDED'") == 16, "every delivery is delivered");
        assertThat(inFlight.get(narrow.getId()).most()).isEqualTo(2);
        assertThat(inFlight.get(wide.getId()).most()).isEqualTo(4);
    }

    @Test
    void destinationKeepsItsLimitWhileItsAttemptsEndOneByOne() {
        deliveriesTo(destination(3), 7);
        Gauge inFlight = new Gauge();
        AtomicInteger begun = new AtomicInteger();
        Semaphore mayEnd = new Semaphore(0);

        started(
                20,
                OFTEN,
                claimed ->
                        inFlight.during(() -> {
                            begun.incrementAndGet();
                            mayEnd.acquireUninterruptibly();
                            succeed(claimed);
                        }));

        try {
            await(() -> begun.get() == 3, "the destination has as many in flight as it may");
            mayEnd.release();
            await(() -> begun.get() >= 4, "the room of the attempt that ended is used");
            pause(200);
            assertThat(begun)
                    .as("one ended and two go on, so there is room for one more, not for three")
                    .hasValue(4);
        } finally {
            mayEnd.release(7);
        }
        await(() -> count("state = 'SUCCEEDED'") == 7, "every delivery is delivered");
        assertThat(inFlight.most()).isEqualTo(3);
    }

    @Test
    void destinationThatIsBusyDoesNotKeepAnotherWaiting() {
        Destination stuck = destination(1);
        Destination other = destination(5);
        List<UUID> toStuck = deliveriesTo(stuck, 4);
        List<UUID> toOther = deliveriesTo(other, 3);
        jdbc.sql(
                        """
                        UPDATE deliveries SET next_attempt_at = now() - interval '1 hour'
                        WHERE destination_id = ?
                        """)
                .param(stuck.getId())
                .update();

        started(
                3,
                OFTEN,
                claimed -> {
                    if (claimed.getDestination().getId().equals(stuck.getId())) {
                        waitUntilTheTestIsOver();
                    } else {
                        succeed(claimed);
                    }
                });

        await(
                () -> toOther.stream().allMatch(id -> state(id).equals("SUCCEEDED")),
                "the deliveries to the other destination are delivered");
        assertThat(toStuck)
                .extracting(this::state)
                .as("one is in flight, and the others wait for it without being claimed")
                .containsExactlyInAnyOrder("IN_FLIGHT", "PENDING", "PENDING", "PENDING");
    }

    @Test
    void roomThatAnEndedAttemptMakesIsUsedAtOnce() {
        deliveriesTo(destination(1), 5);

        started(8, Duration.ofMinutes(1), this::succeed);

        await(
                () -> count("state = 'SUCCEEDED'") == 5,
                "every delivery is delivered, long before the next look at the queue is due");
    }

    @Test
    void instanceThatIsFullDoesNotAskTheQueue() throws Exception {
        deliveriesTo(destination(5), 3);
        AtomicInteger claims = new AtomicInteger();
        DeliveryRepository counting =
                intercepted(call -> {
                    claims.incrementAndGet();
                    return call.proceed();
                });
        CountDownLatch attemptStarted = new CountDownLatch(1);

        started(
                counting,
                new WorkerSettings(1, OFTEN, SOON),
                claimed -> {
                    attemptStarted.countDown();
                    waitUntilTheTestIsOver();
                });

        assertThat(attemptStarted.await(SOON.toSeconds(), TimeUnit.SECONDS)).isTrue();
        Thread.sleep(300);
        assertThat(claims).as("the one claim that filled the instance").hasValue(1);
        assertThat(count("state = 'PENDING'")).isEqualTo(2);
    }

    // Faults

    @Test
    void workerGoesOnAfterAnAttemptThatFailedByAFaultInPostfly(CapturedOutput output) {
        List<UUID> created = deliveriesTo(destination(5), 2);
        UUID broken = created.getFirst();

        DeliveryWorker worker =
                started(
                        1,
                        OFTEN,
                        claimed -> {
                            if (claimed.getId().equals(broken)) {
                                throw new IllegalStateException("the fault of this test");
                            }
                            succeed(claimed);
                        });

        await(() -> state(created.getLast()).equals("SUCCEEDED"), "the other one is delivered");
        await(() -> worker.inFlight() == 0, "the room of the broken attempt is free again");
        assertThat(state(broken)).as("until its claim runs out").isEqualTo("IN_FLIGHT");
        assertThat(output.getOut())
                .contains(
                        "Attempt 1 of delivery "
                                + broken
                                + " was not completed. The delivery is put back in the queue"
                                + " when its claim has run out.")
                .contains("java.lang.IllegalStateException: the fault of this test");
    }

    @Test
    void databaseFaultOfAnAttemptIsLoggedWithoutTheWordsOfTheDatabase(CapturedOutput output) {
        UUID id = deliveriesTo(destination(5), 1).getFirst();

        DeliveryWorker worker =
                started(
                        1,
                        OFTEN,
                        claimed -> {
                            throw new DataIntegrityViolationException(
                                    "Failing row contains (what the destination answered)",
                                    new SQLException("Failing row contains (it)", "23514"));
                        });

        await(() -> output.getOut().contains("was not completed"), "the fault is logged");
        await(() -> worker.inFlight() == 0, "the room of the attempt is free again");
        assertThat(output.getAll())
                .contains(
                        "Attempt 1 of delivery "
                                + id
                                + " was not completed. The delivery is put back in the queue"
                                + " when its claim has run out. The database failed:"
                                + " DataIntegrityViolationException, SQL state 23514")
                .doesNotContain("Failing row");
    }

    /** The lines of an attempt have the ids of its delivery, those of its fault too. */
    @Test
    void attemptHasTheIdsOfItsDeliveryInItsLogContext() {
        Destination destination = destination(5);
        UUID id = deliveriesTo(destination, 1).getFirst();
        AtomicReference<Map<String, String>> seen = new AtomicReference<>();

        try (LogLines lines = LogLines.open()) {
            started(
                    1,
                    OFTEN,
                    claimed -> {
                        seen.set(MDC.getCopyOfContextMap());
                        throw new IllegalStateException("the fault of this test");
                    });

            Map<String, String> fault = lines.contextOf("delivery " + id + " was not completed");
            Map<String, String> expected =
                    Map.of(
                            LogContext.DELIVERY_ID,
                            id.toString(),
                            LogContext.EVENT_ID,
                            jdbc.sql("SELECT event_id FROM deliveries WHERE id = ?")
                                    .param(id)
                                    .query(String.class)
                                    .single(),
                            LogContext.DESTINATION_ID,
                            destination.getId().toString());
            assertThat(seen.get()).as("during the attempt").isEqualTo(expected);
            assertThat(fault).as("the fault").isEqualTo(expected);
        }
    }

    @Test
    void workerGoesOnWhenTheQueueCannotBeReadForAWhile(CapturedOutput output) {
        deliveriesTo(destination(5), 1);
        AtomicInteger claims = new AtomicInteger();
        DeliveryRepository unreachableAtFirst =
                intercepted(call -> {
                    if (claims.incrementAndGet() <= 3) {
                        throw new CannotCreateTransactionException(
                                "Could not open a connection to db.internal.test",
                                new SQLException("db.internal.test refused", "08001"));
                    }
                    return call.proceed();
                });

        started(unreachableAtFirst, new WorkerSettings(4, OFTEN, SOON), this::succeed);

        await(() -> count("state = 'SUCCEEDED'") == 1, "the delivery is delivered in the end");
        await(() -> output.getOut().contains("can be read again"), "the recovery is logged");
        assertThat(output.getAll())
                .contains(
                        "The delivery queue could not be read. Nothing is sent until it can be."
                                + " Postfly tries again every 20 ms. The database failed:"
                                + " CannotCreateTransactionException, SQL state 08001")
                .contains("The delivery queue can be read again")
                .doesNotContain("db.internal.test");
        assertThat(output.getAll().split("The delivery queue could not be read", -1))
                .as("logged once, not at each of the three looks that failed")
                .hasSize(2);
        await(() -> claims.get() >= 7, "the queue has been read three more times");
        assertThat(output.getAll().split("The delivery queue can be read again", -1))
                .as("logged once, not at every look at a queue that answers")
                .hasSize(2);
    }

    @Test
    void faultInPostflyWhileReadingTheQueueIsLoggedInFull(CapturedOutput output) {
        deliveriesTo(destination(5), 1);
        AtomicInteger claims = new AtomicInteger();
        DeliveryRepository brokenAtFirst =
                intercepted(call -> {
                    if (claims.incrementAndGet() == 1) {
                        throw new IllegalStateException("the fault of this test");
                    }
                    return call.proceed();
                });

        started(brokenAtFirst, new WorkerSettings(4, OFTEN, SOON), this::succeed);

        await(() -> count("state = 'SUCCEEDED'") == 1, "the delivery is delivered in the end");
        assertThat(output.getOut())
                .contains("The delivery queue could not be read.")
                .contains("java.lang.IllegalStateException: the fault of this test");
    }

    // Stopping

    @Test
    void stoppingWaitsForTheAttemptsThatAreUnderWay() throws Exception {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        CountDownLatch attemptStarted = new CountDownLatch(1);
        CountDownLatch mayEnd = new CountDownLatch(1);
        DeliveryWorker worker =
                started(
                        4,
                        OFTEN,
                        claimed -> {
                            attemptStarted.countDown();
                            awaitQuietly(mayEnd);
                            succeed(claimed);
                        });
        assertThat(attemptStarted.await(SOON.toSeconds(), TimeUnit.SECONDS)).isTrue();

        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            Runnable stop = worker::stop;
            Future<?> stopping = other.submit(stop);
            Thread.sleep(300);
            assertThat(stopping.isDone()).as("while the attempt is under way").isFalse();
            assertThat(state(id)).isEqualTo("IN_FLIGHT");

            mayEnd.countDown();
            stopping.get(SOON.toSeconds(), TimeUnit.SECONDS);
        }

        assertThat(state(id)).as("stored before the stop returned").isEqualTo("SUCCEEDED");
        assertThat(worker.isRunning()).isFalse();
        assertThat(worker.inFlight()).isZero();
    }

    @Test
    void stoppedWorkerClaimsNothingMore() throws Exception {
        Destination destination = destination(5);
        DeliveryWorker worker = started(4, OFTEN, this::succeed);

        worker.stop();
        UUID id = deliveriesTo(destination, 1).getFirst();
        Thread.sleep(300);

        assertThat(state(id)).isEqualTo("PENDING");
        assertThat(worker.isRunning()).isFalse();
    }

    @Test
    void stoppingGivesUpWhenAnAttemptTakesLongerThanTheTimeToWait(CapturedOutput output) {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        CountDownLatch attemptStarted = new CountDownLatch(1);
        CountDownLatch mayEnd = new CountDownLatch(1);
        DeliveryWorker worker =
                started(
                        deliveries,
                        new WorkerSettings(4, OFTEN, Duration.ofMillis(300)),
                        claimed -> {
                            attemptStarted.countDown();
                            awaitQuietly(mayEnd);
                            throw new IllegalStateException("what it needs has gone away");
                        });
        awaitQuietly(attemptStarted);

        long start = System.nanoTime();
        worker.stop();
        Duration waited = Duration.ofNanos(System.nanoTime() - start);

        assertThat(waited).isBetween(Duration.ofMillis(250), Duration.ofSeconds(5));
        assertThat(worker.isRunning()).isFalse();
        assertThat(state(id)).as("left for the claim to run out").isEqualTo("IN_FLIGHT");
        assertThat(output.getOut())
                .contains(
                        "Stopped waiting for the delivery worker after 300 ms. 1 deliveries are"
                                + " still being sent, and each of them is put back in the queue"
                                + " when its claim has run out.");

        mayEnd.countDown();
        await(() -> worker.inFlight() == 0, "the attempt has ended");
        assertThat(output.getAll())
                .as("an attempt that is cut off by the shutdown fails quietly")
                .doesNotContain("was not completed")
                .doesNotContain("what it needs has gone away");
    }

    @Test
    void workerCanBeStartedAgainAfterAStop() {
        Destination destination = destination(5);
        DeliveryWorker worker = started(4, OFTEN, this::succeed);
        worker.stop();
        UUID id = deliveriesTo(destination, 1).getFirst();

        worker.start();

        assertThat(worker.isRunning()).isTrue();
        await(() -> state(id).equals("SUCCEEDED"), "the delivery is delivered");
    }

    @Test
    void startingTwiceAndStoppingTwiceChangeNothing() {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        List<UUID> attempted = new CopyOnWriteArrayList<>();
        DeliveryWorker worker =
                new DeliveryWorker(
                        deliveries,
                        metrics,
                        claimed -> {
                            attempted.add(claimed.getId());
                            succeed(claimed);
                        },
                        new WorkerSettings(4, OFTEN, SOON));
        workers.add(worker);
        assertThat(worker.isRunning()).isFalse();
        assertThatCode(worker::stop).as("a worker that never ran").doesNotThrowAnyException();

        worker.start();
        worker.start();

        assertThat(queueThreads()).as("one thread looks at the queue").hasSize(1);
        await(() -> state(id).equals("SUCCEEDED"), "the delivery is delivered");
        worker.stop();
        assertThat(queueThreads()).isEmpty();
        assertThatCode(worker::stop).doesNotThrowAnyException();
        assertThat(attempted).containsExactly(id);
    }

    @Test
    void stoppingIsNotHeldUpByTheWaitForTheNextLookAtTheQueue() {
        DeliveryWorker worker = started(4, Duration.ofMinutes(1), this::succeed);

        long start = System.nanoTime();
        worker.stop();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    /**
     * The database can hang while Postfly shuts down. The worker then stops without the answer, and
     * starts nothing with an answer that comes later.
     */
    @Test
    void stoppingDoesNotWaitForEverForAQueueThatDoesNotAnswer(CapturedOutput output)
            throws Exception {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch mayAnswer = new CountDownLatch(1);
        DeliveryRepository hanging =
                intercepted(call -> {
                    asked.countDown();
                    awaitQuietly(mayAnswer);
                    return call.proceed();
                });
        List<UUID> attempted = new CopyOnWriteArrayList<>();
        DeliveryWorker worker =
                started(
                        hanging,
                        new WorkerSettings(4, OFTEN, Duration.ofMillis(300)),
                        claimed -> attempted.add(claimed.getId()));
        awaitQuietly(asked);

        long start = System.nanoTime();
        worker.stop();

        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .isBetween(Duration.ofMillis(250), Duration.ofSeconds(5));
        assertThat(output.getOut())
                .contains("Stopped waiting for the delivery worker after 300 ms. 0 deliveries");

        mayAnswer.countDown();
        await(() -> state(id).equals("IN_FLIGHT"), "the claim that hung has gone through");
        await(() -> queueThreads().isEmpty(), "the thread that looks at the queue has ended");
        assertThat(attempted).as("nothing is attempted after the stop").isEmpty();
        assertThat(worker.inFlight()).isZero();
    }

    @Test
    void workerThatGaveUpWaitingLogsFaultsAgainAfterItIsStartedAgain(CapturedOutput output) {
        Destination destination = destination(5);
        deliveriesTo(destination, 1);
        CountDownLatch attemptStarted = new CountDownLatch(1);
        CountDownLatch mayEnd = new CountDownLatch(1);
        DeliveryWorker worker =
                started(
                        deliveries,
                        new WorkerSettings(4, OFTEN, Duration.ofMillis(100)),
                        claimed -> {
                            attemptStarted.countDown();
                            awaitQuietly(mayEnd);
                            throw new IllegalStateException("fault number " + mayEnd.getCount());
                        });
        awaitQuietly(attemptStarted);
        worker.stop();
        mayEnd.countDown();
        await(() -> worker.inFlight() == 0, "the attempt that was cut off has ended");
        assertThat(output.getAll()).doesNotContain("was not completed");

        UUID second = deliveriesTo(destination, 1).getFirst();
        worker.start();

        await(
                () -> output.getOut().contains("delivery " + second + " was not completed"),
                "the fault of an attempt after the new start is logged");
    }

    // How often the queue is asked

    @Test
    void idleWorkerLooksAtTheQueueOncePerInterval() throws Exception {
        AtomicInteger claims = new AtomicInteger();
        DeliveryRepository counting =
                intercepted(call -> {
                    claims.incrementAndGet();
                    return call.proceed();
                });

        started(counting, new WorkerSettings(4, Duration.ofMillis(100), SOON), this::succeed);
        Thread.sleep(1_000);

        assertThat(claims.get()).as("about ten looks in a second").isBetween(5, 14);
    }

    /**
     * Nothing interrupts the thread that looks at the queue. If something ever does, it must not
     * turn the waiting between two looks into none at all.
     */
    @Test
    void interruptedWorkerStillWaitsBetweenTwoLooksAtTheQueue() throws Exception {
        AtomicInteger claims = new AtomicInteger();
        DeliveryRepository counting =
                intercepted(call -> {
                    claims.incrementAndGet();
                    return call.proceed();
                });
        started(counting, new WorkerSettings(4, Duration.ofMillis(100), SOON), this::succeed);
        Thread.sleep(150);

        queueThreads().forEach(Thread::interrupt);
        int before = claims.get();
        Thread.sleep(1_000);

        assertThat(claims.get() - before).isBetween(5, 14);
    }

    @Test
    void claimIsToldHowManyDeliveriesAreInFlightAtEachDestination() {
        Destination busy = destination(5);
        Destination quick = destination(5);
        deliveriesTo(busy, 2);
        deliveriesTo(quick, 3);
        List<Map<UUID, Integer>> told = new CopyOnWriteArrayList<>();
        DeliveryRepository listening =
                intercepted((call, inFlight) -> {
                    told.add(Map.copyOf(inFlight));
                    return call.proceed();
                });
        CountDownLatch mayEnd = new CountDownLatch(1);

        DeliveryWorker worker =
                started(
                        listening,
                        new WorkerSettings(10, OFTEN, SOON),
                        claimed -> {
                            if (claimed.getDestination().getId().equals(busy.getId())) {
                                awaitQuietly(mayEnd);
                            }
                            succeed(claimed);
                        });

        await(() -> !told.isEmpty(), "the worker has looked at the queue");
        assertThat(told.getFirst()).as("nothing is in flight at the first look").isEmpty();
        await(
                () -> told.getLast().equals(Map.of(busy.getId(), 2)),
                "the claim is told of the two that are in flight, and of nothing that has ended");

        mayEnd.countDown();
        await(() -> worker.inFlight() == 0, "every attempt has ended");
        await(() -> told.getLast().isEmpty(), "the claim is told that nothing is in flight");
    }

    // Attempts that were cut off

    /**
     * A worker that is stopped gives up on an attempt that takes too long. The delivery is not lost
     * by that: when its claim has run out, a worker puts it back in the queue.
     */
    @Test
    void attemptThatAStoppedWorkerGaveUpOnIsMadeAgain(CapturedOutput output) {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        CountDownLatch attemptStarted = new CountDownLatch(1);
        CountDownLatch mayEnd = new CountDownLatch(1);
        AtomicReference<Boolean> storedLate = new AtomicReference<>();
        DeliveryWorker stopped =
                started(
                        deliveries,
                        new WorkerSettings(4, OFTEN, Duration.ofMillis(100)),
                        claimed -> {
                            attemptStarted.countDown();
                            awaitQuietly(mayEnd);
                            storedLate.set(
                                    deliveries.succeed(
                                            claimed.getId(), claimed.getAttemptCount(), 200));
                        });
        List<Integer> attempted = new CopyOnWriteArrayList<>();
        Consumer<Delivery> attempt =
                claimed -> {
                    attempted.add(claimed.getAttemptCount());
                    succeed(claimed);
                };
        try {
            awaitQuietly(attemptStarted);
            stopped.stop();
            assertThat(state(id)).isEqualTo("IN_FLIGHT");

            DeliveryWorker early = started(4, OFTEN, attempt);
            pause(200);
            assertThat(attempted).as("while the claim of the stopped worker holds").isEmpty();
            early.stop();

            data.letTheClaimRunOut(id);
            started(4, OFTEN, attempt);

            await(() -> state(id).equals("SUCCEEDED"), "the delivery is delivered");
            assertThat(attempted)
                    .as("by the attempt after the one that was cut off")
                    .containsExactly(2);
            assertThat(output.getOut())
                    .contains(
                            "Deliveries put back in the queue: 1. Their attempts were cut off"
                                    + " when Postfly stopped or failed, and their claims have run"
                                    + " out. Each of them is sent again, so its destination may"
                                    + " get it twice.");
        } finally {
            mayEnd.countDown();
        }
        await(() -> storedLate.get() != null, "the attempt that was cut off has ended");
        assertThat(storedLate.get()).as("its result comes too late to count").isFalse();
        assertThat(count("state = 'SUCCEEDED' AND attempt_count = 2")).isEqualTo(1);
    }

    @Test
    void attemptThatWasNotCompletedIsMadeAgainWhenItsClaimHasRunOut(CapturedOutput output) {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        List<Integer> attempted = new CopyOnWriteArrayList<>();
        started(
                deliveries,
                new WorkerSettings(4, OFTEN, SOON),
                claimed -> {
                    attempted.add(claimed.getAttemptCount());
                    if (claimed.getAttemptCount() == 1) {
                        throw new IllegalStateException("the fault of this test");
                    }
                    succeed(claimed);
                },
                Duration.ofMillis(50));
        await(() -> attempted.size() == 1, "the first attempt is made");
        pause(300);
        assertThat(state(id)).as("while its claim holds").isEqualTo("IN_FLIGHT");
        assertThat(output.getAll()).doesNotContain("Deliveries put back in the queue");
        double retryingBefore = entered("retrying");

        data.letTheClaimRunOut(id);

        await(() -> state(id).equals("SUCCEEDED"), "the delivery is delivered");
        assertThat(attempted).containsExactly(1, 2);
        assertThat(entered("retrying") - retryingBefore).as("put back").isEqualTo(1);
    }

    @Test
    void abandonedDeliveriesAreLookedForAtTheStartAndThenOnceInEveryInterval() throws Exception {
        AtomicInteger looks = new AtomicInteger();
        DeliveryRepository counting =
                withPutBack(call -> {
                    looks.incrementAndGet();
                    return call.proceed();
                });

        started(
                counting,
                new WorkerSettings(4, OFTEN, SOON),
                this::succeed,
                Duration.ofMillis(200));
        Thread.sleep(1_000);

        assertThat(looks.get()).as("at the start, and about five times after").isBetween(3, 7);
    }

    @Test
    void workerOfTheApplicationLooksForAbandonedDeliveriesEveryHalfAMinute() throws Exception {
        AtomicInteger looks = new AtomicInteger();
        DeliveryRepository counting =
                withPutBack(call -> {
                    looks.incrementAndGet();
                    return call.proceed();
                });

        started(counting, new WorkerSettings(4, OFTEN, SOON), this::succeed);
        Thread.sleep(500);

        assertThat(looks).as("at the start, and not again so soon").hasValue(1);
        assertThat(DeliveryWorker.PUT_BACK_INTERVAL).hasSeconds(30);
    }

    @Test
    void abandonedDeliveryDoesNotWaitForTheNextLookAtTheQueue() {
        UUID id = deliveriesTo(destination(5), 1).getFirst();
        // An instance of Postfly that claims the delivery and is gone.
        assertThat(deliveries.claimDue(1, DeliveryWorker.LEASE_MARGIN, Map.of())).hasSize(1);
        List<Integer> attempted = new CopyOnWriteArrayList<>();
        started(
                deliveries,
                new WorkerSettings(4, Duration.ofMinutes(1), SOON),
                claimed -> {
                    attempted.add(claimed.getAttemptCount());
                    succeed(claimed);
                },
                Duration.ofMillis(100));
        pause(250);

        data.letTheClaimRunOut(id);

        await(
                () -> state(id).equals("SUCCEEDED"),
                "the delivery is delivered, long before the next look at the queue is due");
        assertThat(attempted).containsExactly(2);
    }

    @Test
    void instanceThatIsFullStillPutsBackWhatWasAbandoned() {
        Destination destination = destination(5);
        deliveriesTo(destination, 1);
        CountDownLatch attemptStarted = new CountDownLatch(1);
        started(
                deliveries,
                new WorkerSettings(1, OFTEN, SOON),
                claimed -> {
                    attemptStarted.countDown();
                    waitUntilTheTestIsOver();
                },
                Duration.ofMillis(100));
        awaitQuietly(attemptStarted);
        UUID other = deliveriesTo(destination, 1).getFirst();
        // Another instance of Postfly claims it and is gone.
        assertThat(deliveries.claimDue(1, DeliveryWorker.LEASE_MARGIN, Map.of()))
                .extracting(Delivery::getId)
                .containsExactly(other);

        data.letTheClaimRunOut(other);

        await(() -> state(other).equals("RETRYING"), "the delivery is back in the queue");
        pause(100);
        assertThat(state(other)).as("for an instance that has room").isEqualTo("RETRYING");
    }

    /** Sending does not depend on the look for abandoned deliveries. */
    @Test
    void workerSendsAlthoughItCannotLookForAbandonedDeliveries(CapturedOutput output) {
        deliveriesTo(destination(5), 1);
        DeliveryRepository broken =
                withPutBack(call -> {
                    throw new QueryTimeoutException(
                            "Statement canceled on db.internal.test",
                            new SQLException("canceled on db.internal.test", "57014"));
                });

        started(broken, new WorkerSettings(4, OFTEN, SOON), this::succeed);

        await(() -> count("state = 'SUCCEEDED'") == 1, "the delivery is delivered all the same");
        await(() -> output.getOut().contains("can be read again"), "the recovery is logged");
        assertThat(output.getAll())
                .contains(
                        "The delivery queue could not be read. Nothing is sent until it can be."
                                + " Postfly tries again every 20 ms. The database failed:"
                                + " QueryTimeoutException, SQL state 57014")
                .doesNotContain("db.internal.test");
    }

    // Several instances

    /**
     * Two workers that share nothing but the database, as two instances of Postfly do. An attempt
     * here takes a moment, so that a delivery that both of them took would be in flight twice at
     * the same time.
     */
    @Test
    void twoWorkersOnOneDatabaseNeverAttemptTheSameDeliveryAtTheSameTime() {
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            created.addAll(deliveriesTo(destination(10), 80));
        }
        Set<UUID> underWay = ConcurrentHashMap.newKeySet();
        List<UUID> attemptedTwiceAtOnce = new CopyOnWriteArrayList<>();
        Map<UUID, AtomicInteger> attempts = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> byWorker = new ConcurrentHashMap<>();

        for (String name : List.of("one", "two")) {
            started(
                    8,
                    OFTEN,
                    claimed -> {
                        if (!underWay.add(claimed.getId())) {
                            attemptedTwiceAtOnce.add(claimed.getId());
                        }
                        attempts.computeIfAbsent(claimed.getId(), id -> new AtomicInteger())
                                .incrementAndGet();
                        byWorker.computeIfAbsent(name, key -> new AtomicInteger())
                                .incrementAndGet();
                        pause(3);
                        underWay.remove(claimed.getId());
                        succeed(claimed);
                    });
        }

        await(() -> count("state = 'SUCCEEDED'") == 240, "every delivery is delivered");
        assertThat(attemptedTwiceAtOnce).isEmpty();
        assertThat(attempts.keySet()).containsExactlyInAnyOrderElementsOf(created);
        assertThat(attempts.values()).extracting(AtomicInteger::get).containsOnly(1);
        assertThat(count("attempt_count = 1")).isEqualTo(240);
        assertThat(byWorker.keySet()).as("both workers took part").containsOnly("one", "two");
    }

    /** A destination that may have this many deliveries in flight at once. */
    private Destination destination(int maxConcurrency) {
        Destination destination = new Destination("Billing", "https://billing.test/hooks");
        destination.setMaxConcurrency(maxConcurrency);
        return destinations.saveAndFlush(destination);
    }

    /** Pending deliveries to the destination, due now, each of an event of its own. */
    private List<UUID> deliveriesTo(Destination destination, int count) {
        Source source = data.source("s-" + UUID.randomUUID());
        Connection connection = data.connection(source, destination);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(data.delivery(data.event(source), connection).getId());
        }
        return ids;
    }

    private DeliveryWorker started(
            int concurrency, Duration pollInterval, Consumer<Delivery> attempt) {
        return started(deliveries, new WorkerSettings(concurrency, pollInterval, SOON), attempt);
    }

    private DeliveryWorker started(
            DeliveryRepository queue, WorkerSettings settings, Consumer<Delivery> attempt) {
        return started(new DeliveryWorker(queue, metrics, attempt, settings));
    }

    /**
     * @param putBackInterval how often the worker looks for deliveries whose claim has run out,
     *     which is every half a minute for the other workers here
     */
    private DeliveryWorker started(
            DeliveryRepository queue,
            WorkerSettings settings,
            Consumer<Delivery> attempt,
            Duration putBackInterval) {
        return started(new DeliveryWorker(queue, metrics, attempt, settings, putBackInterval));
    }

    private DeliveryWorker started(DeliveryWorker worker) {
        workers.add(worker);
        worker.start();
        return worker;
    }

    /** Ends the attempt as one that the destination answered with 200. */
    private void succeed(Delivery claimed) {
        deliveries.succeed(claimed.getId(), claimed.getAttemptCount(), 200);
    }

    private String state(UUID id) {
        return jdbc.sql("SELECT state FROM deliveries WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    private long count(String condition) {
        return jdbc.sql("SELECT count(*) FROM deliveries WHERE " + condition)
                .query(Long.class)
                .single();
    }

    /** How many deliveries entered the state at this instance, as the metrics count them. */
    private double entered(String state) {
        return meters.get("postfly.deliveries").tag("state", state).counter().count();
    }

    private static void await(BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + SOON.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Waited in vain until " + what);
            }
            pause(10);
        }
    }

    private void waitUntilTheTestIsOver() {
        awaitQuietly(testIsOver);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new AssertionError("Nothing opened the latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** The threads of workers that look at the queue right now, in this test or left by another. */
    private static List<Thread> queueThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals("postfly-delivery-worker"))
                .toList();
    }

    /** One call of the worker to the queue, which a test can let through or not. */
    @FunctionalInterface
    private interface Call {
        Object proceed() throws Throwable;
    }

    /** What a test does with a call. */
    @FunctionalInterface
    private interface CallHandler {
        Object handle(Call call) throws Throwable;
    }

    /** What a test does with a call of {@code claimDue} and what it says is in flight. */
    @FunctionalInterface
    private interface ClaimListener {
        Object handle(Call call, Map<UUID, Integer> inFlight) throws Throwable;
    }

    private DeliveryRepository intercepted(CallHandler handler) {
        return intercepted((call, inFlight) -> handler.handle(call));
    }

    /**
     * The real repository, with the worker's calls of {@code claimDue} passed through the handler
     * first.
     */
    private DeliveryRepository intercepted(ClaimListener handler) {
        return intercepted(
                "claimDue",
                3,
                (call, arguments) -> {
                    @SuppressWarnings("unchecked")
                    Map<UUID, Integer> inFlight = (Map<UUID, Integer>) arguments[2];
                    return handler.handle(call, inFlight);
                });
    }

    /**
     * The real repository, with the worker's calls of {@code putBackAbandoned} passed through the
     * handler first.
     */
    private DeliveryRepository withPutBack(CallHandler handler) {
        return intercepted("putBackAbandoned", 0, (call, arguments) -> handler.handle(call));
    }

    /** What a test does with a call and its arguments. */
    @FunctionalInterface
    private interface ArgumentsHandler {
        Object handle(Call call, Object[] arguments) throws Throwable;
    }

    /** The real repository, with the calls of one method passed through the handler first. */
    private DeliveryRepository intercepted(String name, int parameters, ArgumentsHandler handler) {
        return (DeliveryRepository)
                Proxy.newProxyInstance(
                        DeliveryRepository.class.getClassLoader(),
                        new Class<?>[] {DeliveryRepository.class},
                        (proxy, method, arguments) -> {
                            Call call =
                                    () -> {
                                        try {
                                            return method.invoke(deliveries, arguments);
                                        } catch (InvocationTargetException e) {
                                            throw e.getCause();
                                        }
                                    };
                            boolean theOneToHandle =
                                    method.getName().equals(name)
                                            && method.getParameterCount() == parameters;
                            return theOneToHandle
                                    ? handler.handle(call, arguments)
                                    : call.proceed();
                        });
    }

    /** Counts how many are inside at once, and remembers the most there ever were. */
    private static final class Gauge {

        private final AtomicInteger now = new AtomicInteger();
        private final AtomicInteger most = new AtomicInteger();

        void during(Runnable work) {
            most.accumulateAndGet(now.incrementAndGet(), Math::max);
            try {
                work.run();
            } finally {
                now.decrementAndGet();
            }
        }

        int most() {
            return most.get();
        }
    }
}
