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

/** Taking due deliveries off the queue, and putting one back. */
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

    @Test
    void releasedDeliveryIsPendingAgainAndDueAfterTheDelay() {
        Delivery pending = pendingDelivery(destination(10_000, false));
        Delivery claimed = claimDue(10, MARGIN).getFirst();
        backdate(claimed.getId());

        boolean released =
                deliveries.release(
                        claimed.getId(), claimed.getAttemptCount(), Duration.ofMillis(2_500));

        assertThat(released).isTrue();
        Delivery after = deliveries.findById(pending.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.PENDING);
        assertThat(after.getAttemptCount()).as("the claim was not an attempt").isZero();
        assertThat(after.getNextAttemptAt()).isEqualTo(databaseNow().plusMillis(2_500));
        assertThat(after.getLockedUntil()).isNull();
        assertThat(after.getUpdatedAt()).isEqualTo(databaseNow());
        assertThat(after.getCreatedAt()).isBefore(after.getUpdatedAt());
        assertThat(claimDue(10, MARGIN)).as("not due yet").isEmpty();
    }

    @Test
    void releasedDeliveryThatHadAttemptsWaitsForARetryAgain() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET state = 'RETRYING', attempt_count = 3, last_status = 503
                        WHERE id = ?
                        """)
                .param(delivery.getId())
                .update();
        Delivery claimed = claimDue(10, MARGIN).getFirst();

        assertThat(deliveries.release(claimed.getId(), 4, Duration.ofSeconds(1))).isTrue();

        Delivery after = deliveries.findById(delivery.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getAttemptCount()).isEqualTo(3);
        assertThat(after.getLastStatus()).isEqualTo(503);
        assertThat(after.getNextAttemptAt()).isEqualTo(databaseNow().plusSeconds(1));
    }

    @Test
    void deliveryReleasedWithoutADelayCanBeClaimedAgainAtOnce() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        claimDue(10, MARGIN);

        assertThat(deliveries.release(delivery.getId(), 1, Duration.ZERO)).isTrue();

        Delivery again = claimDue(10, MARGIN).getFirst();
        assertThat(again.getId()).isEqualTo(delivery.getId());
        assertThat(again.getAttemptCount()).isEqualTo(1);
    }

    @Test
    void releaseChangesNothingWhenTheClaimIsOfAnotherAttempt() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        claimDue(10, MARGIN);
        Map<String, Object> claimed = data.deliveryRow(delivery.getId());

        assertThat(deliveries.release(delivery.getId(), 2, Duration.ZERO)).isFalse();
        assertThat(deliveries.release(delivery.getId(), 0, Duration.ZERO)).isFalse();

        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(claimed);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"PENDING", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED"})
    void releaseChangesNothingWhenTheDeliveryIsNotInFlight(DeliveryState state) {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        jdbc.sql("UPDATE deliveries SET state = ?, attempt_count = 1 WHERE id = ?")
                .params(state.name(), delivery.getId())
                .update();
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(deliveries.release(delivery.getId(), 1, Duration.ZERO)).isFalse();

        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    @Test
    void releaseOfAnUnknownDeliveryReturnsFalse() {
        assertThat(deliveries.release(UUID.randomUUID(), 1, Duration.ZERO)).isFalse();
    }

    private Destination destination(int timeoutMs, boolean paused) {
        Destination destination = new Destination("Billing", "https://example.com/hooks");
        destination.setTimeoutMs(timeoutMs);
        destination.setPaused(paused);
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
    private List<Delivery> claimDue(int limit, Duration leaseMargin) {
        entityManager.clear();
        return deliveries.claimDue(limit, leaseMargin);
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
