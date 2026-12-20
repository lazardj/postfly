package org.postfly.retention;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The deletion of old events, against the database. These tests commit their rows, because the
 * deletion commits each batch, and clean up afterwards.
 */
@IntegrationTest
class RetentionTests {

    private static final Instant BEFORE = Instant.parse("2026-11-01T00:00:00Z");
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    @Autowired private Retention retention;

    @Autowired private EventRepository events;

    @Autowired private SourceRepository sources;

    @Autowired private ConnectionRepository connections;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final ExecutorService others = Executors.newVirtualThreadPerTaskExecutor();
    private Source source;
    private Connection connection;

    @BeforeEach
    void setUp() {
        data.deleteEverything();
        source = data.source("orders");
        connection = data.connection(source, data.destination("https://billing.test/hooks"));
    }

    @AfterEach
    void cleanUp() {
        others.shutdownNow();
        data.deleteEverything();
    }

    @Test
    void eventsReceivedBeforeTheMomentGoWithTheirDeliveriesAndAttempts() {
        Event old = receivedAt(BEFORE.minusMillis(1));
        Event atTheMoment = receivedAt(BEFORE);
        Event newer = receivedAt(BEFORE.plusSeconds(1));
        UUID oldDelivery = failedDelivery(old);
        UUID newerDelivery = failedDelivery(newer);

        long deleted = retention.deleteReceivedBefore(BEFORE, () -> true);

        assertThat(deleted).isEqualTo(1);
        assertThat(eventIds()).containsExactly(atTheMoment.getId(), newer.getId());
        assertThat(ids("SELECT id FROM deliveries")).containsExactly(newerDelivery);
        assertThat(ids("SELECT delivery_id FROM delivery_attempts"))
                .as("the attempts of the newer delivery, and none of the old one")
                .containsOnly(newerDelivery)
                .hasSize(2)
                .doesNotContain(oldDelivery);
        assertThat(sources.count()).as("the source stays").isOne();
        assertThat(connections.count()).as("the connection stays").isOne();
    }

    @Test
    void nothingIsDeletedWhenNoEventIsThatOld() {
        receivedAt(BEFORE);
        failedDelivery(receivedAt(BEFORE.plusSeconds(60)));

        assertThat(retention.deleteReceivedBefore(BEFORE, () -> true)).isZero();
        assertThat(events.count()).isEqualTo(2);
    }

    @Test
    void eventsGoInBatchesUntilNoneIsLeft() {
        List<Event> old = new ArrayList<>();
        for (int day = 5; day >= 1; day--) {
            old.add(receivedAt(BEFORE.minus(Duration.ofDays(day))));
        }
        Event newer = receivedAt(BEFORE.plusSeconds(1));
        AtomicInteger batches = new AtomicInteger();

        long deleted =
                inBatchesOf(2).deleteReceivedBefore(BEFORE, () -> batches.incrementAndGet() > 0);

        assertThat(deleted).isEqualTo(5);
        assertThat(batches).as("2, 2 and the last one").hasValue(3);
        assertThat(eventIds()).containsExactly(newer.getId());
    }

    /** A batch that finds as many as it may could have left some: the next one looks. */
    @Test
    void batchThatIsFullIsFollowedByAnotherOne() {
        for (int day = 4; day >= 1; day--) {
            receivedAt(BEFORE.minus(Duration.ofDays(day)));
        }
        AtomicInteger batches = new AtomicInteger();

        long deleted =
                inBatchesOf(2).deleteReceivedBefore(BEFORE, () -> batches.incrementAndGet() > 0);

        assertThat(deleted).isEqualTo(4);
        assertThat(batches).as("2, 2, and one that finds none").hasValue(3);
        assertThat(events.count()).isZero();
    }

    @Test
    void oldestEventsGoFirstAndNoBatchFollowsWhenItIsToldToStop() {
        Event newest = receivedAt(BEFORE.minus(Duration.ofDays(1)));
        Event oldest = receivedAt(BEFORE.minus(Duration.ofDays(3)));
        Event between = receivedAt(BEFORE.minus(Duration.ofDays(2)));
        AtomicInteger batches = new AtomicInteger();

        long deleted =
                inBatchesOf(2).deleteReceivedBefore(BEFORE, () -> batches.incrementAndGet() == 1);

        assertThat(deleted).isEqualTo(2);
        assertThat(eventIds()).containsExactly(newest.getId());
        assertThat(events.existsById(oldest.getId()) || events.existsById(between.getId()))
                .isFalse();
    }

    @Test
    void nothingIsDeletedWhenItIsToldToStopBeforeTheFirstBatch() {
        receivedAt(BEFORE.minus(Duration.ofDays(1)));

        assertThat(retention.deleteReceivedBefore(BEFORE, () -> false)).isZero();
        assertThat(events.count()).isOne();
    }

    /**
     * A setting of millions of days comes to a moment that PostgreSQL does not take. No event is
     * that old, and the deletion does not fail.
     */
    @Test
    void momentBeforeAnyEventDeletesNothing() {
        Event event = receivedAt(Instant.EPOCH);

        long deleted =
                retention.deleteReceivedBefore(
                        Instant.now().minus(Duration.ofDays(Integer.MAX_VALUE)), () -> true);

        assertThat(deleted).isZero();
        assertThat(eventIds()).containsExactly(event.getId());
    }

    /** Such as a replay that stores deliveries of the event: it is not waited for. */
    @Test
    void eventThatSomethingHoldsIsLeftForTheNextTime() throws Exception {
        Event held = receivedAt(BEFORE.minus(Duration.ofDays(2)));
        Event free = receivedAt(BEFORE.minus(Duration.ofDays(1)));

        long deleted =
                transaction.execute(status -> {
                    assertThat(events.lockIfPresent(held.getId())).isTrue();
                    Future<Long> deletion =
                            others.submit(() -> retention.deleteReceivedBefore(BEFORE, () -> true));
                    return finishesWithoutWaiting(deletion);
                });

        assertThat(deleted).isOne();
        assertThat(events.existsById(free.getId())).isFalse();
        assertThat(eventIds()).containsExactly(held.getId());
        assertThat(retention.deleteReceivedBefore(BEFORE, () -> true)).as("the next time").isOne();
        assertThat(events.count()).isZero();
    }

    /** It does not wait in a circle either: the batch is over, the next day takes the rest. */
    @Test
    void batchThatCanDeleteNoneOfWhatItFoundIsTheLast() {
        Event held = receivedAt(BEFORE.minus(Duration.ofDays(2)));
        receivedAt(BEFORE.minus(Duration.ofDays(1)));
        AtomicInteger batches = new AtomicInteger();

        long deleted =
                transaction.execute(status -> {
                    events.lockIfPresent(held.getId());
                    Future<Long> deletion =
                            others.submit(() ->
                                    inBatchesOf(1)
                                            .deleteReceivedBefore(
                                                    BEFORE, () -> batches.incrementAndGet() > 0));
                    return finishesWithoutWaiting(deletion);
                });

        assertThat(deleted).isZero();
        assertThat(batches).hasValue(1);
        assertThat(events.count()).isEqualTo(2);
    }

    /**
     * The source first, as its deletion takes it. Without that, the deletion of old events would
     * hold an event of the source while the deletion of the source holds the deliveries of the
     * event, each waiting for the other.
     */
    @Test
    void deletionOfTheSourceIsWaitedForBeforeAnEventIsHeld() throws Exception {
        receivedAt(BEFORE.minus(Duration.ofDays(1)));
        Source another = data.source("invoices");
        Event ofAnother = receivedAt(another, BEFORE.minus(Duration.ofDays(1)));

        Future<Long> deletion =
                transaction.execute(status -> {
                    assertThat(
                                    jdbc.sql("DELETE FROM sources WHERE id = ?")
                                            .param(source.getId())
                                            .update())
                            .isOne();
                    Future<Long> started =
                            others.submit(() -> retention.deleteReceivedBefore(BEFORE, () -> true));
                    awaitThatItWaitsFor(started, "sources");
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                .as("the event of the other source; that of the deleted one went with it")
                .isOne();
        assertThat(events.existsById(ofAnother.getId())).isFalse();
        assertThat(events.count()).isZero();
    }

    /**
     * The connections before the deliveries. Deleting a connection takes its deliveries, and two
     * deletions that met half-way in them would wait for each other.
     */
    @Test
    void deletionOfAConnectionIsWaitedForBeforeADeliveryIsDeleted() throws Exception {
        Event old = receivedAt(BEFORE.minus(Duration.ofDays(1)));
        failedDelivery(old);

        Future<Long> deletion =
                transaction.execute(status -> {
                    assertThat(
                                    jdbc.sql("DELETE FROM connections WHERE id = ?")
                                            .param(connection.getId())
                                            .update())
                            .isOne();
                    Future<Long> started =
                            others.submit(() -> retention.deleteReceivedBefore(BEFORE, () -> true));
                    awaitThatItWaitsFor(started, "connections");
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isOne();
        assertThat(events.count()).isZero();
        assertThat(ids("SELECT id FROM deliveries")).isEmpty();
    }

    /** The connections of the deliveries of the events, each once, and no others. */
    @Test
    void connectionsThroughWhichTheEventsHaveDeliveriesAreKept() throws Exception {
        Connection second = data.connection(source, data.destination("https://ledger.test/hooks"));
        Connection unused = data.connection(source, data.destination("https://crm.test/hooks"));
        Event first = receivedAt(BEFORE);
        Event other = receivedAt(BEFORE);
        failedDelivery(first);
        failedDelivery(first);
        jdbc.sql(
                        """
                        INSERT INTO deliveries (event_id, connection_id, destination_id, state)
                        VALUES (?, ?, ?, 'SUCCEEDED')
                        """)
                .params(other.getId(), second.getId(), second.getDestination().getId())
                .update();

        Future<Integer> deletion =
                transaction.execute(status -> {
                    assertThat(connections.lockByEventIds(List.of(first.getId(), other.getId())))
                            .containsExactly(connection.getId(), second.getId());
                    assertThat(connections.lockByEventIds(List.of())).isEmpty();
                    Future<Integer> started =
                            others.submit(() ->
                                    jdbc.sql("DELETE FROM connections WHERE id = ?")
                                            .param(second.getId())
                                            .update());
                    data.awaitThatItWaits(started);
                    assertThat(
                                    jdbc.sql("DELETE FROM connections WHERE id = ?")
                                            .param(unused.getId())
                                            .update())
                            .as("a connection without such a delivery goes at once")
                            .isOne();
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isOne();
    }

    // Helpers

    private Retention inBatchesOf(int size) {
        return new Retention(events, sources, connections, transaction, size);
    }

    private Event receivedAt(Instant moment) {
        return receivedAt(source, moment);
    }

    /** An event of the source, as if it had arrived at that moment. */
    private Event receivedAt(Source of, Instant moment) {
        Event event = data.event(of);
        jdbc.sql("UPDATE events SET received_at = ? WHERE id = ?")
                .params(moment.atOffset(ZoneOffset.UTC), event.getId())
                .update();
        return event;
    }

    /** A delivery of the event through the connection that failed after two attempts. */
    private UUID failedDelivery(Event event) {
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO deliveries
                                  (event_id, connection_id, destination_id, state, attempt_count)
                                VALUES (?, ?, ?, 'FAILED', 2)
                                RETURNING id
                                """)
                        .params(
                                event.getId(),
                                connection.getId(),
                                connection.getDestination().getId())
                        .query(UUID.class)
                        .single();
        for (int number = 1; number <= 2; number++) {
            jdbc.sql(
                            """
                            INSERT INTO delivery_attempts
                              (delivery_id, attempt_number, status_code, duration_ms)
                            VALUES (?, ?, 500, 12)
                            """)
                    .params(id, number)
                    .update();
        }
        return id;
    }

    private List<UUID> eventIds() {
        return ids("SELECT id FROM events ORDER BY received_at, id");
    }

    private List<UUID> ids(String query) {
        return jdbc.sql(query).query(UUID.class).list();
    }

    private static <T> T finishesWithoutWaiting(Future<T> task) {
        try {
            return task.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("The deletion of old events did not go through", e);
        }
    }

    /**
     * Returns once the other session waits for a row of the table. A session that waits for a row
     * holds the lock of that row while it waits for the transaction that has it.
     */
    private void awaitThatItWaitsFor(Future<?> otherSession, String table) {
        data.awaitThatItWaits(otherSession);
        List<String> tables =
                jdbc.sql(
                                """
                                SELECT c.relname
                                FROM pg_locks held
                                JOIN pg_class c ON c.oid = held.relation
                                WHERE held.locktype = 'tuple'
                                  AND held.granted
                                  AND held.pid IN (SELECT pid FROM pg_locks WHERE NOT granted)
                                """)
                        .query(String.class)
                        .list();
        assertThat(tables).as("the tables whose rows it waits for").containsExactly(table);
    }
}
