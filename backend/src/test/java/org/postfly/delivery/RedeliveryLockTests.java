package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.destinations.Destination;
import org.postfly.events.Event;
import org.postfly.events.EventDeliveries.DeliveryView;
import org.postfly.events.EventRepository;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What happens when something is sent again while what it belongs to is being deleted: whoever
 * comes second waits, and then goes by what the first one left. Nobody fails, and nobody waits for
 * someone who waits for them. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class RedeliveryLockTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final UUID UNKNOWN = UUID.fromString("0193a6b2-7c1e-7000-8000-000000000001");

    @Autowired private RedeliveryService service;

    @Autowired private SourceRepository sources;

    @Autowired private EventRepository events;

    @Autowired private ConnectionRepository connections;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final ExecutorService others = Executors.newVirtualThreadPerTaskExecutor();
    private RedeliveryApi rows;
    private Source source;

    @BeforeEach
    void setUp() {
        data.deleteEverything();
        rows = new RedeliveryApi(null, null, jdbc);
        source = data.source("orders");
    }

    @AfterEach
    void cleanUp() {
        others.shutdownNow();
        data.deleteEverything();
    }

    // What keeps a source, an event and a connection from being deleted

    @Test
    void sourceThatIsKeptIsNotDeletedBeforeTheTransactionEnds() throws Exception {
        Source another = data.source("invoices");

        Future<Integer> deletion =
                transaction.execute(status -> {
                    assertThat(sources.lockAgainstDeletion(List.of(source.getId(), UNKNOWN)))
                            .as("the sources that there are")
                            .containsExactly(source.getId());
                    Future<Integer> started = others.submit(() -> delete("sources", source));
                    data.awaitThatItWaits(started);
                    assertThat(delete("sources", another))
                            .as("a source that is not kept goes at once")
                            .isEqualTo(1);
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(sources.count()).isZero();
    }

    @Test
    void sourcesAreKeptInTheOrderOfTheirIdsWhateverOrderTheyAreNamedIn() {
        Source second = data.source("invoices");
        Source third = data.source("refunds");
        // A row that is changed is written anew, behind the others. So the table no longer has
        // the sources in the order of their ids.
        jdbc.sql("UPDATE sources SET name = name WHERE id = ?").param(source.getId()).update();

        List<UUID> kept =
                transaction.execute(status -> {
                    // Without the index the database reads the table as it lies. The order of
                    // the answer then comes from the statement, or from nowhere.
                    jdbc.sql("SET LOCAL enable_indexscan = off").update();
                    jdbc.sql("SET LOCAL enable_bitmapscan = off").update();
                    return sources.lockAgainstDeletion(
                            List.of(third.getId(), source.getId(), second.getId()));
                });

        assertThat(kept).containsExactly(source.getId(), second.getId(), third.getId());
    }

    @Test
    void keepingNoSourceAsksTheDatabaseNothing() {
        SourceRepository asked = mock(SourceRepository.class);
        when(asked.lockAgainstDeletion(any())).thenCallRealMethod();

        assertThat(asked.lockAgainstDeletion(Set.of())).isEmpty();

        verify(asked, never()).lockForKeyShare(any());
        List<UUID> kept = transaction.execute(status -> sources.lockAgainstDeletion(Set.of()));
        assertThat(kept).as("and the repository itself answers the same").isEmpty();
    }

    /** Keeping a source is not changing it: its settings and its webhooks are not held up. */
    @Test
    void sourceThatIsKeptCanBeChangedAndTakesEvents() {
        transaction.executeWithoutResult(status -> {
            sources.lockAgainstDeletion(List.of(source.getId()));
            Future<?> change =
                    others.submit(() ->
                            jdbc.sql("UPDATE sources SET name = 'Renamed' WHERE id = ?")
                                    .param(source.getId())
                                    .update());
            Future<?> webhook = others.submit(() -> data.event(source));
            finishesWithoutWaiting(change, "the change of the source");
            finishesWithoutWaiting(webhook, "the event of the source");
        });

        assertThat(sources.findById(source.getId()).orElseThrow().getName()).isEqualTo("Renamed");
        assertThat(events.count()).isEqualTo(1);
    }

    @Test
    void eventThatIsKeptIsNotDeletedBeforeTheTransactionEnds() throws Exception {
        Event event = data.event(source);
        Event another = data.event(source);

        Future<Integer> deletion =
                transaction.execute(status -> {
                    assertThat(events.lockIfPresent(event.getId())).isTrue();
                    assertThat(events.lockIfPresent(UNKNOWN)).isFalse();
                    assertThat(events.lockIfPresent(source.getId())).isFalse();
                    Future<Integer> started = others.submit(() -> delete("events", event));
                    data.awaitThatItWaits(started);
                    assertThat(delete("events", another)).isEqualTo(1);
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(events.count()).isZero();
    }

    @Test
    void sourceOfAnEventIsReadWithoutTheEvent() {
        Event event = data.event(source);

        assertThat(events.findSourceId(event.getId())).contains(source.getId());
        assertThat(events.findSourceId(UNKNOWN)).isEmpty();
        assertThat(events.findSourceId(source.getId())).isEmpty();
    }

    @Test
    void connectionsOfASourceAreKeptWhetherTheyAreEnabledOrNot() throws Exception {
        Connection first = data.connection(source, destination("a"));
        Connection disabled = data.connection(source, destination("b"), null, false);
        Connection third = data.connection(source, destination("c"));
        Connection ofAnother = data.connection(data.source("invoices"), destination("d"));

        List<Future<Integer>> deletions =
                transaction.execute(status -> {
                    assertThat(connections.lockBySourceId(source.getId()))
                            .as("every connection of the source, the oldest first")
                            .extracting(Connection::getId)
                            .containsExactly(first.getId(), disabled.getId(), third.getId());
                    Future<Integer> ofTheDisabled =
                            others.submit(() -> delete("connections", disabled));
                    data.awaitThatItWaits(ofTheDisabled);
                    Future<Integer> ofTheThird = others.submit(() -> delete("connections", third));
                    assertThat(delete("connections", ofAnother))
                            .as("a connection of another source goes at once")
                            .isEqualTo(1);
                    Future<?> change =
                            others.submit(() ->
                                    jdbc.sql("UPDATE connections SET name = 'Renamed' WHERE id = ?")
                                            .param(first.getId())
                                            .update());
                    finishesWithoutWaiting(change, "the change of a connection");
                    return List.of(ofTheDisabled, ofTheThird);
                });

        for (Future<Integer> deletion : deletions) {
            assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        }
        assertThat(connections.findAllByOrderById())
                .extracting(Connection::getId)
                .containsExactly(first.getId());
    }

    /** Keeping a connection is not changing it: its settings are not held up. */
    @Test
    void connectionsToADestinationAreKeptAndCanBeChanged() throws Exception {
        Destination destination = destination("a");
        Source invoices = data.source("invoices");
        Connection first = data.connection(source, destination);
        Connection disabled = data.connection(invoices, destination, null, false);
        Connection third = data.connection(source, destination);
        Connection toAnother = data.connection(source, destination("b"));

        Future<Integer> deletion =
                transaction.execute(status -> {
                    assertThat(connections.lockByDestinationId(destination.getId()))
                            .as("every connection to the destination, the oldest first")
                            .containsExactly(first.getId(), disabled.getId(), third.getId());
                    assertThat(connections.lockByDestinationId(UNKNOWN)).isEmpty();
                    Future<Integer> started = others.submit(() -> delete("connections", disabled));
                    data.awaitThatItWaits(started);
                    assertThat(delete("connections", toAnother))
                            .as("a connection to another destination goes at once")
                            .isEqualTo(1);
                    Future<?> change =
                            others.submit(() ->
                                    jdbc.sql("UPDATE connections SET name = 'Renamed' WHERE id = ?")
                                            .param(first.getId())
                                            .update());
                    finishesWithoutWaiting(change, "the change of a connection");
                    return started;
                });

        assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
    }

    @Test
    void sourcesThatSendToADestinationAreEachNamedOnce() {
        Destination destination = destination("a");
        Source invoices = data.source("invoices");
        Source refunds = data.source("refunds");
        data.connection(source, destination);
        data.connection(source, destination);
        data.connection(invoices, destination, null, false);
        data.connection(refunds, destination("b"));

        assertThat(connections.findSourceIdsByDestinationId(destination.getId()))
                .containsExactlyInAnyOrder(source.getId(), invoices.getId());
        assertThat(connections.findSourceIdsByDestinationId(UNKNOWN)).isEmpty();
    }

    // A replay that meets a deletion

    @Test
    void replayThatMeetsTheDeletionOfItsSourceWaitsAndThenFindsNoEvent() throws Exception {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        Future<Optional<List<DeliveryView>>> replay =
                whileItIsDeleted("sources", source, () -> service.replay(event.getId(), all()));

        assertThat(replay.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(rows.deliveries()).isZero();
    }

    @Test
    void replayThatMeetsTheDeletionOfItsEventWaitsAndThenFindsNoEvent() throws Exception {
        data.connection(source, destination("a"));
        Event event = data.event(source);

        Future<Optional<List<DeliveryView>>> replay =
                whileItIsDeleted("events", event, () -> service.replay(event.getId(), all()));

        assertThat(replay.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(rows.deliveries()).isZero();
    }

    @Test
    void replayThatMeetsTheDeletionOfAConnectionWaitsAndThenGoesThroughTheOthers()
            throws Exception {
        Connection going = data.connection(source, destination("a"));
        Connection staying = data.connection(source, destination("b"));
        Event event = data.event(source);

        Future<Optional<List<DeliveryView>>> replay =
                whileItIsDeleted("connections", going, () -> service.replay(event.getId(), all()));

        assertThat(replay.get(PATIENCE.toSeconds(), TimeUnit.SECONDS).orElseThrow())
                .extracting(DeliveryView::connectionId)
                .containsExactly(staying.getId());
        assertThat(rows.deliveries()).isEqualTo(1);
    }

    @Test
    void replayThroughAConnectionThatIsDeletedMeanwhileIsRefused() {
        Connection going = data.connection(source, destination("a"));
        data.connection(source, destination("b"));
        Event event = data.event(source);
        JsonFields named = fields("{\"connectionIds\": [\"%s\"]}".formatted(going.getId()));

        Future<Optional<List<DeliveryView>>> replay =
                whileItIsDeleted("connections", going, () -> service.replay(event.getId(), named));

        assertThatThrownBy(() -> replay.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(InvalidInputException.class)
                .hasMessage(
                        "The value of connectionIds names a connection that the source of this"
                                + " event does not have.");
        assertThat(rows.deliveries()).isZero();
    }

    // A retry that meets a deletion

    @Test
    void retryThatMeetsTheDeletionOfItsConnectionWaitsAndThenFindsNoDelivery() throws Exception {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = rows.failed(data.event(source).getId(), connection);

        Future<Optional<DeliveryView>> retry =
                whileItIsDeleted("connections", connection, () -> service.retry(failed));

        assertThat(retry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(rows.deliveries()).isZero();
    }

    @Test
    void retryThatMeetsTheDeletionOfItsSourceWaitsAndThenFindsNoDelivery() throws Exception {
        Connection connection = data.connection(source, destination("a"));
        UUID failed = rows.failed(data.event(source).getId(), connection);

        Future<Optional<DeliveryView>> retry =
                whileItIsDeleted("sources", source, () -> service.retry(failed));

        assertThat(retry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(rows.deliveries()).isZero();
    }

    /** As the deletion of old events deletes an event, without its source and its connection. */
    @Test
    void retryThatMeetsTheDeletionOfItsEventWaitsAndThenFindsNoDelivery() throws Exception {
        Connection connection = data.connection(source, destination("a"));
        Event event = data.event(source);
        UUID failed = rows.failed(event.getId(), connection);

        Future<Optional<DeliveryView>> retry =
                whileItIsDeleted("events", event, () -> service.retry(failed));

        assertThat(retry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEmpty();
        assertThat(rows.deliveries()).isZero();
    }

    @Test
    void bulkRetryThatMeetsTheDeletionOfAnEventWaitsAndThenRetriesTheRest() throws Exception {
        Destination destination = destination("a");
        Connection connection = data.connection(source, destination);
        Event going = data.event(source);
        rows.failed(going.getId(), connection);
        UUID left = rows.failed(data.event(source).getId(), connection);

        Future<Integer> bulkRetry =
                whileItIsDeleted("events", going, () -> service.retryFailed(failedAt(destination)));

        assertThat(bulkRetry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(rows.repeatsOf(left)).hasSize(1);
        assertThat(rows.deliveries()).isEqualTo(2);
    }

    @Test
    void eventsOfDeliveriesThatFailedAtTheEndOfTheLimitsOrLaterAreNotKept() {
        Connection connection = data.connection(source, destination("a"));
        Instant noon = Instant.parse("2026-12-01T12:00:00Z");
        Event before = data.event(source);
        Event atTheEnd = data.event(source);
        rows.failed(before.getId(), connection, noon.minusMillis(1));
        rows.failed(atTheEnd.getId(), connection, noon);

        List<UUID> kept =
                transaction.execute(status ->
                        deliveries.lockEventsOfFailed(
                                connection.getDestination().getId(), null, noon));

        assertThat(kept).containsExactly(before.getId());
    }

    /** The events of the deliveries that a bulk retry retries, and no others. */
    @Test
    void eventsOfTheFailedDeliveriesThatABulkRetryRetriesAreKept() throws Exception {
        Destination destination = destination("a");
        Connection connection = data.connection(source, destination);
        Connection toAnother = data.connection(source, destination("b"));
        Instant noon = Instant.parse("2026-12-01T12:00:00Z");
        Event retried = data.event(source);
        Event retriedAgain = data.event(source);
        Event repeated = data.event(source);
        Event tooEarly = data.event(source);
        Event elsewhere = data.event(source);
        Event pending = data.event(source);
        rows.failed(retried.getId(), connection, noon);
        rows.failed(retried.getId(), connection, noon.plusSeconds(1));
        // A retry that failed again, now: within the limits below, which have no end.
        rows.repeatOf(
                rows.failed(retriedAgain.getId(), connection, noon), "manual_retry", "FAILED");
        rows.repeatOf(rows.failed(repeated.getId(), connection, noon), "manual_retry", "PENDING");
        rows.failed(tooEarly.getId(), connection, noon.minusSeconds(3600));
        rows.failed(elsewhere.getId(), toAnother, noon);
        data.delivery(pending, connection);

        List<Future<Integer>> deletions =
                transaction.execute(status -> {
                    assertThat(
                                    deliveries.lockEventsOfFailed(
                                            destination.getId(), noon.minusSeconds(60), null))
                            .as("each event once, in the order of their ids")
                            .containsExactly(retried.getId(), retriedAgain.getId());
                    Future<Integer> ofTheRetried = others.submit(() -> delete("events", retried));
                    data.awaitThatItWaits(ofTheRetried);
                    Future<Integer> ofTheRetriedAgain =
                            others.submit(() -> delete("events", retriedAgain));
                    for (Event free : List.of(repeated, tooEarly, elsewhere, pending)) {
                        assertThat(delete("events", free)).as("an event that is not kept").isOne();
                    }
                    return List.of(ofTheRetried, ofTheRetriedAgain);
                });

        for (Future<Integer> deletion : deletions) {
            assertThat(deletion.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        }
        assertThat(events.count()).isZero();
    }

    @Test
    void bulkRetryThatMeetsTheDeletionOfAConnectionWaitsAndThenRetriesTheRest() throws Exception {
        Destination destination = destination("a");
        Connection going = data.connection(source, destination);
        Connection staying = data.connection(source, destination);
        rows.failed(data.event(source).getId(), going);
        rows.failed(data.event(source).getId(), going);
        UUID left = rows.failed(data.event(source).getId(), staying);

        Future<Integer> bulkRetry =
                whileItIsDeleted(
                        "connections", going, () -> service.retryFailed(failedAt(destination)));

        assertThat(bulkRetry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(rows.repeatsOf(left)).hasSize(1);
        assertThat(rows.deliveries()).isEqualTo(2);
    }

    @Test
    void bulkRetryThatMeetsTheDeletionOfASourceWaitsAndThenRetriesTheRest() throws Exception {
        Destination destination = destination("a");
        Source staying = data.source("invoices");
        Connection going = data.connection(source, destination);
        Connection ofTheOther = data.connection(staying, destination);
        rows.failed(data.event(source).getId(), going);
        UUID left = rows.failed(data.event(staying).getId(), ofTheOther);

        Future<Integer> bulkRetry =
                whileItIsDeleted(
                        "sources", source, () -> service.retryFailed(failedAt(destination)));

        assertThat(bulkRetry.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(rows.repeatsOf(left)).hasSize(1);
        assertThat(rows.deliveries()).isEqualTo(2);
    }

    // Helpers

    /**
     * Deletes the row in a transaction, starts the task in another session, and ends the
     * transaction once the task waits for it.
     *
     * @return the task, which goes on when this returns
     */
    private <T> Future<T> whileItIsDeleted(String table, Object row, Callable<T> task) {
        return transaction.execute(status -> {
            assertThat(delete(table, row)).isEqualTo(1);
            Future<T> started = others.submit(task);
            data.awaitThatItWaits(started);
            return started;
        });
    }

    /**
     * @param row a source, an event or a connection
     * @return how many rows were deleted
     */
    private int delete(String table, Object row) {
        UUID id =
                switch (row) {
                    case Source source -> source.getId();
                    case Event event -> event.getId();
                    case Connection connection -> connection.getId();
                    default -> throw new IllegalArgumentException("Not a row: " + row);
                };
        return jdbc.sql("DELETE FROM " + table + " WHERE id = ?").param(id).update();
    }

    private static void finishesWithoutWaiting(Future<?> task, String what) {
        try {
            task.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError(what + " did not go through", e);
        }
    }

    private Destination destination(String name) {
        return data.destination("https://" + name + ".test/hooks");
    }

    private JsonFields all() {
        return fields("{}");
    }

    private JsonFields failedAt(Destination destination) {
        return JsonFields.of(
                data.json("{\"destinationId\": \"%s\"}".formatted(destination.getId())),
                RedeliveryService.FIELDS_OF_A_BULK_RETRY);
    }

    private JsonFields fields(String body) {
        return JsonFields.of(data.json(body), RedeliveryService.FIELDS_OF_A_REPLAY);
    }
}
