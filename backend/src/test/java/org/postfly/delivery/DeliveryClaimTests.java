package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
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
import org.postfly.destinations.NewDestination;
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

    @Test
    void claimsAPendingDeliveryForItsFirstAttempt() {
        Delivery pending = pendingDelivery(destination(10_000, false));
        backdate(pending.id());

        Delivery claimed = deliveries.claimDue(10, MARGIN).getFirst();

        assertThat(claimed.id()).isEqualTo(pending.id());
        assertThat(claimed.state()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(claimed.attemptCount()).as("the number of the attempt to make").isEqualTo(1);
        assertThat(claimed.nextAttemptAt()).isNull();
        assertThat(claimed.lockedUntil())
                .as("the destination's timeout plus the margin")
                .isEqualTo(databaseNow().plusSeconds(10 + 30));
        assertThat(claimed.updatedAt()).isEqualTo(databaseNow());
        assertThat(claimed.createdAt()).isBefore(claimed.updatedAt());
        assertThat(claimed.eventId()).isEqualTo(pending.eventId());
        assertThat(claimed.connectionId()).isEqualTo(pending.connectionId());
        assertThat(claimed.destinationId()).isEqualTo(pending.destinationId());
        assertThat(claimed.origin()).isEqualTo(DeliveryOrigin.INGEST);
        assertThat(claimed.lastStatus()).isNull();
        assertThat(claimed.lastError()).isNull();
        assertThat(deliveries.findById(pending.id())).contains(claimed);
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
                .param(delivery.id())
                .update();

        Delivery claimed = deliveries.claimDue(10, MARGIN).getFirst();

        assertThat(claimed.id()).isEqualTo(delivery.id());
        assertThat(claimed.state()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(claimed.attemptCount()).isEqualTo(4);
        assertThat(claimed.nextAttemptAt()).isNull();
        assertThat(claimed.lastStatus()).as("of the attempt before").isEqualTo(503);
        assertThat(claimed.lastError()).isEqualTo("HTTP 503");
    }

    @Test
    void claimLastsForTheTimeoutOfTheDestinationPlusTheMargin() {
        Delivery slow = pendingDelivery(destination(120_000, false));
        Delivery fast = pendingDelivery(destination(1_500, false));

        assertThat(deliveries.claimDue(10, Duration.ofMillis(2_250)))
                .extracting(Delivery::id, Delivery::lockedUntil)
                .containsExactly(
                        tuple(slow.id(), databaseNow().plusMillis(120_000 + 2_250)),
                        tuple(fast.id(), databaseNow().plusMillis(1_500 + 2_250)));
    }

    @Test
    void leavesADeliveryThatIsNotDueYet() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        dueIn(delivery.id(), "1 second");
        Delivery before = deliveries.findById(delivery.id()).orElseThrow();

        assertThat(deliveries.claimDue(10, MARGIN)).isEmpty();
        assertThat(deliveries.findById(delivery.id())).contains(before);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"IN_FLIGHT", "SUCCEEDED", "FAILED", "FILTERED"})
    void leavesDeliveriesThatAreNotWaiting(DeliveryState state) {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        // With a time that has come, so that only the state keeps the delivery where it is.
        jdbc.sql("UPDATE deliveries SET state = ? WHERE id = ?")
                .params(state.name(), delivery.id())
                .update();
        Delivery before = deliveries.findById(delivery.id()).orElseThrow();

        assertThat(deliveries.claimDue(10, MARGIN)).isEmpty();
        assertThat(deliveries.findById(delivery.id())).contains(before);
    }

    @Test
    void leavesDeliveriesToAPausedDestinationUntilItIsResumed() {
        Destination paused = destination(10_000, true);
        Delivery held = pendingDelivery(paused);
        Delivery other = pendingDelivery(destination(10_000, false));

        assertThat(deliveries.claimDue(10, MARGIN))
                .extracting(Delivery::id)
                .containsExactly(other.id());
        assertThat(deliveries.findById(held.id())).contains(held);

        resume(paused);

        assertThat(deliveries.claimDue(10, MARGIN))
                .extracting(Delivery::id)
                .containsExactly(held.id());
    }

    @Test
    void claimsTheLongestDueFirstAndNoMoreThanTheLimit() {
        Destination destination = destination(10_000, false);
        Delivery dueForOneMinute = pendingDelivery(destination);
        Delivery dueForThreeMinutes = pendingDelivery(destination);
        Delivery dueForTwoMinutes = pendingDelivery(destination);
        dueIn(dueForOneMinute.id(), "-1 minute");
        dueIn(dueForThreeMinutes.id(), "-3 minutes");
        dueIn(dueForTwoMinutes.id(), "-2 minutes");

        assertThat(deliveries.claimDue(2, MARGIN))
                .extracting(Delivery::id)
                .containsExactly(dueForThreeMinutes.id(), dueForTwoMinutes.id());
        assertThat(deliveries.claimDue(2, MARGIN))
                .extracting(Delivery::id)
                .containsExactly(dueForOneMinute.id());
        assertThat(deliveries.claimDue(2, MARGIN)).isEmpty();
    }

    @Test
    void deliveriesDueSinceTheSameMomentAreReturnedOldestFirst() {
        Destination destination = destination(10_000, false);
        Delivery first = pendingDelivery(destination);
        Delivery second = pendingDelivery(destination);
        Delivery third = pendingDelivery(destination);

        assertThat(deliveries.claimDue(10, MARGIN))
                .extracting(Delivery::id)
                .containsExactly(first.id(), second.id(), third.id());
    }

    @Test
    void deliveryThatIsDueExactlyNowIsClaimed() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        dueIn(delivery.id(), "0 seconds");

        assertThat(deliveries.claimDue(10, MARGIN)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void claimsNothingWhenTheLimitIsNotPositive(int limit) {
        Delivery delivery = pendingDelivery(destination(10_000, false));

        assertThat(deliveries.claimDue(limit, MARGIN)).isEmpty();
        assertThat(deliveries.findById(delivery.id())).contains(delivery);
    }

    @Test
    void releasedDeliveryIsPendingAgainAndDueAfterTheDelay() {
        Delivery pending = pendingDelivery(destination(10_000, false));
        Delivery claimed = deliveries.claimDue(10, MARGIN).getFirst();

        boolean released =
                deliveries.release(claimed.id(), claimed.attemptCount(), Duration.ofMillis(2_500));

        assertThat(released).isTrue();
        Delivery after = deliveries.findById(pending.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.PENDING);
        assertThat(after.attemptCount()).as("the claim was not an attempt").isZero();
        assertThat(after.nextAttemptAt()).isEqualTo(databaseNow().plusMillis(2_500));
        assertThat(after.lockedUntil()).isNull();
        assertThat(deliveries.claimDue(10, MARGIN)).as("not due yet").isEmpty();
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
                .param(delivery.id())
                .update();
        Delivery claimed = deliveries.claimDue(10, MARGIN).getFirst();

        assertThat(deliveries.release(claimed.id(), 4, Duration.ofSeconds(1))).isTrue();

        Delivery after = deliveries.findById(delivery.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.attemptCount()).isEqualTo(3);
        assertThat(after.lastStatus()).isEqualTo(503);
        assertThat(after.nextAttemptAt()).isEqualTo(databaseNow().plusSeconds(1));
    }

    @Test
    void deliveryReleasedWithoutADelayCanBeClaimedAgainAtOnce() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        deliveries.claimDue(10, MARGIN);

        assertThat(deliveries.release(delivery.id(), 1, Duration.ZERO)).isTrue();

        Delivery again = deliveries.claimDue(10, MARGIN).getFirst();
        assertThat(again.id()).isEqualTo(delivery.id());
        assertThat(again.attemptCount()).isEqualTo(1);
    }

    @Test
    void releaseChangesNothingWhenTheClaimIsOfAnotherAttempt() {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        Delivery claimed = deliveries.claimDue(10, MARGIN).getFirst();

        assertThat(deliveries.release(delivery.id(), 2, Duration.ZERO)).isFalse();
        assertThat(deliveries.release(delivery.id(), 0, Duration.ZERO)).isFalse();

        assertThat(deliveries.findById(delivery.id())).contains(claimed);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"PENDING", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED"})
    void releaseChangesNothingWhenTheDeliveryIsNotInFlight(DeliveryState state) {
        Delivery delivery = pendingDelivery(destination(10_000, false));
        jdbc.sql("UPDATE deliveries SET state = ?, attempt_count = 1 WHERE id = ?")
                .params(state.name(), delivery.id())
                .update();
        Delivery before = deliveries.findById(delivery.id()).orElseThrow();

        assertThat(deliveries.release(delivery.id(), 1, Duration.ZERO)).isFalse();

        assertThat(deliveries.findById(delivery.id())).contains(before);
    }

    @Test
    void releaseOfAnUnknownDeliveryReturnsFalse() {
        assertThat(deliveries.release(UUID.randomUUID(), 1, Duration.ZERO)).isFalse();
    }

    private Destination destination(int timeoutMs, boolean paused) {
        return destinations.insert(
                new NewDestination(
                        "Billing", "https://example.com/hooks", null, null, timeoutMs, 5, paused));
    }

    /** A pending delivery to the destination, due now. */
    private Delivery pendingDelivery(Destination destination) {
        Source source = data.source("s-" + UUID.randomUUID());
        Connection connection = data.connection(source, destination);
        return data.delivery(data.event(source), connection);
    }

    private void resume(Destination destination) {
        destinations
                .update(
                        new Destination(
                                destination.id(),
                                destination.name(),
                                destination.url(),
                                destination.headers(),
                                destination.signingSecret(),
                                destination.timeoutMs(),
                                destination.maxConcurrency(),
                                false,
                                destination.createdAt(),
                                destination.updatedAt()))
                .orElseThrow();
    }

    /** Makes the delivery due at the database's now() plus the interval, which can be negative. */
    private void dueIn(UUID id, String interval) {
        jdbc.sql("UPDATE deliveries SET next_attempt_at = now() + CAST(? AS interval) WHERE id = ?")
                .params(interval, id)
                .update();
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
