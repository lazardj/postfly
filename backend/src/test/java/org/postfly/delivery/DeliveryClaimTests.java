package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** Taking due deliveries off the queue. */
@IntegrationTest
@Transactional
class DeliveryClaimTests {

    private static final Duration MARGIN = Duration.ofSeconds(30);

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void claimsAPendingDeliveryForItsFirstAttempt() {
        Delivery pending = pendingDelivery(destination(10_000, false));
        backdate(pending.getId());

        Delivery claimed = claimDue(10, MARGIN).getFirst();

        assertThat(claimed.getId()).isEqualTo(pending.getId());
        assertThat(claimed.getState()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(claimed.getAttemptCount()).as("the number of the attempt to make").isEqualTo(1);
        assertThat(claimed.getNextAttemptAt()).isNull();
        assertThat(claimed.getLockedUntil())
                .as("the destination's timeout plus the margin")
                .isEqualTo(databaseNow().plusSeconds(10 + 30));
        assertThat(claimed.getUpdatedAt()).isEqualTo(databaseNow());
        assertThat(claimed.getCreatedAt()).isBefore(claimed.getUpdatedAt());
        assertThat(claimed.getEvent().getId()).isEqualTo(pending.getEvent().getId());
        assertThat(claimed.getConnection().getId()).isEqualTo(pending.getConnection().getId());
        assertThat(claimed.getDestination().getId()).isEqualTo(pending.getDestination().getId());
        assertThat(claimed.getOrigin()).isEqualTo(DeliveryOrigin.INGEST);
        assertThat(claimed.getLastStatus()).isNull();
        assertThat(claimed.getLastError()).isNull();
        assertThat(find(pending.getId()))
                .as("what the claim returned is what is stored")
                .usingRecursiveComparison()
                .comparingOnlyFields(
                        "id",
                        "state",
                        "origin",
                        "attemptCount",
                        "nextAttemptAt",
                        "lockedUntil",
                        "lastStatus",
                        "lastError",
                        "createdAt",
                        "updatedAt")
                .isEqualTo(claimed);
    }

    @Test
    void claimsADeliveryThatWaitsForARetry() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET state = 'RETRYING', attempt_count = 3, last_status = 503,
                            last_error = 'HTTP 503', next_attempt_at = now() - interval '1 second'
                        WHERE id = ?
                        """)
                .param(delivery.getId())
                .update();

        Delivery claimed = claimDue(10, MARGIN).getFirst();

        assertThat(claimed.getId()).isEqualTo(delivery.getId());
        assertThat(claimed.getState()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(claimed.getAttemptCount()).isEqualTo(4);
        assertThat(claimed.getNextAttemptAt()).isNull();
        assertThat(claimed.getLastStatus()).as("of the attempt before").isEqualTo(503);
        assertThat(claimed.getLastError()).isEqualTo("HTTP 503");
    }

    @Test
    void claimLastsForTheTimeoutOfTheDestinationPlusTheMargin() {
        Delivery slow = pendingDelivery(destination(120_000, false));
        Delivery fast = pendingDelivery(destination(1_500, false));

        assertThat(claimDue(10, Duration.ofMillis(2_250)))
                .extracting(Delivery::getId, Delivery::getLockedUntil)
                .containsExactly(
                        tuple(slow.getId(), databaseNow().plusMillis(120_000 + 2_250)),
                        tuple(fast.getId(), databaseNow().plusMillis(1_500 + 2_250)));
    }

    @Test
    void leavesADeliveryThatIsNotDueYet() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        dueIn(delivery.getId(), "1 second");
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(claimDue(10, MARGIN)).isEmpty();
        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"IN_FLIGHT", "SUCCEEDED", "FAILED", "FILTERED"})
    void leavesDeliveriesThatAreNotWaiting(DeliveryState state) {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        // With a time that has come, so that only the state keeps the delivery where it is.
        jdbc.sql("UPDATE deliveries SET state = ? WHERE id = ?")
                .params(state.name(), delivery.getId())
                .update();
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(claimDue(10, MARGIN)).isEmpty();
        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    @Test
    void leavesDeliveriesToAPausedDestinationUntilItIsResumed() {
        Destination paused = destination(10_000, true);
        Delivery held = pendingDelivery(paused);
        Delivery other = pendingDelivery(destination(10_000, false));
        Map<String, Object> before = data.deliveryRow(held.getId());

        assertThat(claimDue(10, MARGIN)).extracting(Delivery::getId).containsExactly(other.getId());
        assertThat(data.deliveryRow(held.getId())).isEqualTo(before);

        resume(paused);

        assertThat(claimDue(10, MARGIN)).extracting(Delivery::getId).containsExactly(held.getId());
    }

    /**
     * The order has to come from the statement, and not from the way the database happens to read
     * the rows. So this runs twice: with the index on the due time, which hands the rows over in
     * that order anyway, and without indexes, where the rows come as they lie in the table. The
     * deliveries are written in an order that is not the answer, whether the rows are taken from
     * the first one on or from the last.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void claimsTheLongestDueFirstAndNoMoreThanTheLimit(boolean withIndexes) {
        if (!withIndexes) {
            readWholeTablesInTheOrderOfWriting();
        }
        Destination destination = destination(10_000, false);
        Delivery dueForTwoMinutes = pendingDelivery(destination);
        Delivery dueForOneMinute = pendingDelivery(destination);
        Delivery dueForThreeMinutes = pendingDelivery(destination);
        dueIn(dueForTwoMinutes.getId(), "-2 minutes");
        dueIn(dueForOneMinute.getId(), "-1 minute");
        dueIn(dueForThreeMinutes.getId(), "-3 minutes");

        assertThat(claimDue(2, MARGIN))
                .extracting(Delivery::getId)
                .containsExactly(dueForThreeMinutes.getId(), dueForTwoMinutes.getId());
        assertThat(claimDue(2, MARGIN))
                .extracting(Delivery::getId)
                .containsExactly(dueForOneMinute.getId());
        assertThat(claimDue(2, MARGIN)).isEmpty();
    }

    @Test
    void deliveriesDueSinceTheSameMomentAreReturnedOldestFirst() {
        Destination destination = destination(10_000, false);
        Delivery first = pendingDelivery(destination);
        Delivery second = pendingDelivery(destination);
        Delivery third = pendingDelivery(destination);
        data.storeDeliveriesAgainNewestFirst(List.of(first.getId(), second.getId(), third.getId()));

        assertThat(claimDue(10, MARGIN))
                .extracting(Delivery::getId)
                .containsExactly(first.getId(), second.getId(), third.getId());
    }

    @Test
    void deliveryThatIsDueExactlyNowIsClaimed() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        dueIn(delivery.getId(), "0 seconds");

        assertThat(claimDue(10, MARGIN)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void claimsNothingWhenTheLimitIsNotPositive(int limit) {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(claimDue(limit, MARGIN)).isEmpty();
        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    /**
     * Which deliveries are taken has to come from the statement, as in {@link
     * #claimsTheLongestDueFirstAndNoMoreThanTheLimit}, so this runs with and without indexes too.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void destinationGetsNoMoreThanMayBeInFlightToIt(boolean withIndexes) {
        if (!withIndexes) {
            readWholeTablesInTheOrderOfWriting();
        }
        Destination destination = destinationWithRoomFor(3);
        Delivery dueForThreeMinutes = pendingDelivery(destination);
        Delivery dueForFiveMinutes = pendingDelivery(destination);
        Delivery dueForOneMinute = pendingDelivery(destination);
        Delivery dueForFourMinutes = pendingDelivery(destination);
        Delivery dueForTwoMinutes = pendingDelivery(destination);
        dueIn(dueForThreeMinutes.getId(), "-3 minutes");
        dueIn(dueForFiveMinutes.getId(), "-5 minutes");
        dueIn(dueForOneMinute.getId(), "-1 minute");
        dueIn(dueForFourMinutes.getId(), "-4 minutes");
        dueIn(dueForTwoMinutes.getId(), "-2 minutes");
        Map<String, Object> fourth = data.deliveryRow(dueForTwoMinutes.getId());
        Map<String, Object> fifth = data.deliveryRow(dueForOneMinute.getId());

        assertThat(claimDue(10, MARGIN))
                .extracting(Delivery::getId)
                .containsExactly(
                        dueForFiveMinutes.getId(),
                        dueForFourMinutes.getId(),
                        dueForThreeMinutes.getId());
        assertThat(data.deliveryRow(dueForTwoMinutes.getId()))
                .as("what does not fit stays as it is")
                .isEqualTo(fourth);
        assertThat(data.deliveryRow(dueForOneMinute.getId())).isEqualTo(fifth);
    }

    @Test
    void whatTheCallerHasInFlightTakesUpRoom() {
        Destination destination = destinationWithRoomFor(3);
        Delivery first = pendingDelivery(destination);
        Delivery second = pendingDelivery(destination);
        Delivery third = pendingDelivery(destination);
        dueIn(first.getId(), "-3 minutes");
        dueIn(second.getId(), "-2 minutes");
        dueIn(third.getId(), "-1 minute");
        UUID id = destination.getId();

        assertThat(claimDue(10, MARGIN, Map.of(id, 3))).as("full").isEmpty();
        assertThat(claimDue(10, MARGIN, Map.of(id, 2)))
                .extracting(Delivery::getId)
                .containsExactly(first.getId());
        assertThat(claimDue(10, MARGIN, Map.of(id, 1)))
                .extracting(Delivery::getId)
                .containsExactly(second.getId(), third.getId());
    }

    /** The limit of a destination can have been lowered while deliveries were in flight to it. */
    @Test
    void destinationWithMoreInFlightThanItMayHaveGetsNothing() {
        Destination destination = destinationWithRoomFor(2);
        Delivery delivery = pendingDelivery(destination);
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(claimDue(10, MARGIN, Map.of(destination.getId(), 5))).isEmpty();
        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    /**
     * Nothing checks the limit of a destination yet when it is saved. A limit that makes no sense
     * must not make the claim fail, because the claim is for all destinations.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void destinationThatMayHaveNothingInFlightGetsNothing(int maxConcurrency) {
        Delivery held = pendingDelivery(destinationWithRoomFor(maxConcurrency));
        Delivery other = pendingDelivery(destinationWithRoomFor(1));

        assertThat(claimDue(10, MARGIN)).extracting(Delivery::getId).containsExactly(other.getId());
        assertThat(find(held.getId()).getState()).isEqualTo(DeliveryState.PENDING);
    }

    @Test
    void fullDestinationDoesNotKeepAnotherWaiting() {
        Destination slow = destinationWithRoomFor(1);
        Destination other = destinationWithRoomFor(5);
        Delivery slowFirst = pendingDelivery(slow);
        Delivery slowSecond = pendingDelivery(slow);
        Delivery otherFirst = pendingDelivery(other);
        Delivery otherSecond = pendingDelivery(other);
        dueIn(slowFirst.getId(), "-3 hours");
        dueIn(slowSecond.getId(), "-2 hours");
        dueIn(otherFirst.getId(), "-2 seconds");
        dueIn(otherSecond.getId(), "-1 second");

        assertThat(claimDue(2, MARGIN))
                .as("one is all the slow destination has room for")
                .extracting(Delivery::getId)
                .containsExactly(slowFirst.getId(), otherFirst.getId());
        assertThat(claimDue(10, MARGIN, Map.of(slow.getId(), 1)))
                .as("what is in flight to one destination takes up no room at another")
                .extracting(Delivery::getId)
                .containsExactly(otherSecond.getId());
        assertThat(claimDue(10, MARGIN, Map.of(other.getId(), 5)))
                .extracting(Delivery::getId)
                .containsExactly(slowSecond.getId());
    }

    @Test
    void limitOfTheClaimCountsAcrossDestinations() {
        Destination one = destinationWithRoomFor(5);
        Destination other = destinationWithRoomFor(5);
        Delivery oneFirst = pendingDelivery(one);
        Delivery oneSecond = pendingDelivery(one);
        Delivery otherFirst = pendingDelivery(other);
        Delivery otherSecond = pendingDelivery(other);
        dueIn(oneFirst.getId(), "-4 minutes");
        dueIn(otherFirst.getId(), "-3 minutes");
        dueIn(oneSecond.getId(), "-2 minutes");
        dueIn(otherSecond.getId(), "-1 minute");

        assertThat(claimDue(2, MARGIN))
                .as("the longest due of both destinations, not two of the same one")
                .extracting(Delivery::getId)
                .containsExactly(oneFirst.getId(), otherFirst.getId());
        assertThat(claimDue(3, MARGIN))
                .extracting(Delivery::getId)
                .containsExactly(oneSecond.getId(), otherSecond.getId());
    }

    @Test
    void changedLimitOfADestinationCountsFromTheNextClaimOn() {
        Destination destination = destinationWithRoomFor(1);
        Delivery first = pendingDelivery(destination);
        Delivery second = pendingDelivery(destination);
        Delivery third = pendingDelivery(destination);
        dueIn(first.getId(), "-3 minutes");
        dueIn(second.getId(), "-2 minutes");
        dueIn(third.getId(), "-1 minute");
        UUID id = destination.getId();

        assertThat(claimDue(10, MARGIN)).extracting(Delivery::getId).containsExactly(first.getId());
        assertThat(claimDue(10, MARGIN, Map.of(id, 1))).isEmpty();

        Destination stored = destinations.findById(id).orElseThrow();
        stored.setMaxConcurrency(3);
        destinations.saveAndFlush(stored);

        assertThat(claimDue(10, MARGIN, Map.of(id, 1)))
                .extracting(Delivery::getId)
                .containsExactly(second.getId(), third.getId());
    }

    @Test
    void inFlightAtADestinationThatIsNotThereChangesNothing() {
        Delivery delivery = pendingDelivery(destination(10_000, false));

        assertThat(claimDue(10, MARGIN, Map.of(UUID.randomUUID(), 99)))
                .extracting(Delivery::getId)
                .containsExactly(delivery.getId());
    }

    private Destination destination(int timeoutMs, boolean paused) {
        Destination destination = new Destination("Billing", "https://billing.test/hooks");
        destination.setTimeoutMs(timeoutMs);
        destination.setPaused(paused);
        return destinations.saveAndFlush(destination);
    }

    /** A destination that may have this many deliveries in flight at once. */
    private Destination destinationWithRoomFor(int maxConcurrency) {
        Destination destination = new Destination("Billing", "https://billing.test/hooks");
        destination.setMaxConcurrency(maxConcurrency);
        return destinations.saveAndFlush(destination);
    }

    /** A pending delivery to the destination, due now. */
    private Delivery pendingDelivery(Destination destination) {
        Source source = data.source("s-" + UUID.randomUUID());
        Connection connection = data.connection(source, destination);
        return data.delivery(data.event(source), connection);
    }

    /**
     * Claims as a worker does: with nothing that Hibernate has read before. A delivery that this
     * test's transaction has already read would come back as it was read then.
     */
    private List<Delivery> claimDue(int limit, Duration leaseMargin, Map<UUID, Integer> inFlight) {
        entityManager.clear();
        return deliveries.claimDue(limit, leaseMargin, inFlight);
    }

    /** Claims as a worker that has nothing in flight. */
    private List<Delivery> claimDue(int limit, Duration leaseMargin) {
        return claimDue(limit, leaseMargin, Map.of());
    }

    /** Reads the delivery from the database, and not from what Hibernate has read before. */
    private Delivery find(UUID id) {
        entityManager.clear();
        return deliveries.findById(id).orElseThrow();
    }

    private void resume(Destination destination) {
        destination.setPaused(false);
        destinations.saveAndFlush(destination);
    }

    /** Makes the delivery due at the database's now() plus the interval, which can be negative. */
    private void dueIn(UUID id, String interval) {
        jdbc.sql("UPDATE deliveries SET next_attempt_at = now() + CAST(? AS interval) WHERE id = ?")
                .params(interval, id)
                .update();
    }

    /**
     * For the rest of the test's transaction, makes the database read whole tables instead of using
     * indexes, and gives it an empty table of deliveries, in which rows lie in the order in which
     * they are written. In a table that earlier tests have used, new rows fill the gaps that those
     * left, in no order that a test could rely on.
     */
    private void readWholeTablesInTheOrderOfWriting() {
        jdbc.sql("SET LOCAL enable_indexscan = off").update();
        jdbc.sql("SET LOCAL enable_indexonlyscan = off").update();
        jdbc.sql("SET LOCAL enable_bitmapscan = off").update();
        jdbc.sql("TRUNCATE deliveries CASCADE").update();
    }

    /** Moves the row's timestamps into the past, so a later change of updated_at shows. */
    private void backdate(UUID id) {
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET created_at = now() - interval '1 hour',
                            updated_at = now() - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(id)
                .update();
    }

    /** The database's now(), which stays the same for the whole test transaction. */
    private Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
