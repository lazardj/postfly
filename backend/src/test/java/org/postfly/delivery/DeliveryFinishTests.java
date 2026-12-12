package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** Ending a claimed attempt: delivered, to be tried again, or failed. */
@IntegrationTest
@Transactional
class DeliveryFinishTests {

    private static final Duration MARGIN = Duration.ofSeconds(30);

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void succeededDeliveryIsDoneAndKeepsTheStatusOfTheAnswer() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.id());

        assertThat(deliveries.succeed(claimed.id(), 1, 204)).isTrue();

        Delivery after = deliveries.findById(claimed.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.lastStatus()).isEqualTo(204);
        assertThat(after.lastError()).isNull();
        assertThat(after.attemptCount()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNull();
        assertThat(after.lockedUntil()).isNull();
        assertThat(after.updatedAt()).isEqualTo(databaseNow());
        assertThat(after.createdAt()).isBefore(after.updatedAt());
        assertThat(deliveries.claimDue(10, MARGIN)).as("never due again").isEmpty();
    }

    @Test
    void deliveryToRetryIsDueAfterTheDelay() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.id());

        assertThat(deliveries.retryLater(claimed.id(), 1, 503, null, Duration.ofMillis(12_500)))
                .isTrue();

        Delivery after = deliveries.findById(claimed.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.nextAttemptAt()).isEqualTo(databaseNow().plusMillis(12_500));
        assertThat(after.lastStatus()).isEqualTo(503);
        assertThat(after.lastError()).isNull();
        assertThat(after.attemptCount()).isEqualTo(1);
        assertThat(after.lockedUntil()).isNull();
        assertThat(after.updatedAt()).isEqualTo(databaseNow());
        assertThat(deliveries.claimDue(10, MARGIN)).as("not due yet").isEmpty();
    }

    @Test
    void deliveryToRetryKeepsTheErrorWhenThereWasNoAnswer() {
        Delivery claimed = claim(pendingDelivery());

        deliveries.retryLater(claimed.id(), 1, null, "Timed out after 10000 ms", Duration.ZERO);

        Delivery after = deliveries.findById(claimed.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.lastStatus()).isNull();
        assertThat(after.lastError()).isEqualTo("Timed out after 10000 ms");
    }

    @Test
    void deliveryToRetryWithoutADelayIsClaimedAgainAsTheNextAttempt() {
        Delivery claimed = claim(pendingDelivery());
        deliveries.retryLater(claimed.id(), 1, 503, null, Duration.ZERO);

        Delivery again = deliveries.claimDue(10, MARGIN).getFirst();

        assertThat(again.id()).isEqualTo(claimed.id());
        assertThat(again.attemptCount()).isEqualTo(2);
        assertThat(again.state()).isEqualTo(DeliveryState.IN_FLIGHT);
    }

    @Test
    void failedDeliveryIsDoneAndKeepsWhatWentWrong() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.id());

        assertThat(deliveries.fail(claimed.id(), 1, null, "The address is blocked")).isTrue();

        Delivery after = deliveries.findById(claimed.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.FAILED);
        assertThat(after.lastStatus()).isNull();
        assertThat(after.lastError()).isEqualTo("The address is blocked");
        assertThat(after.attemptCount()).isEqualTo(1);
        assertThat(after.nextAttemptAt()).isNull();
        assertThat(after.lockedUntil()).isNull();
        assertThat(after.updatedAt()).isEqualTo(databaseNow());
        assertThat(deliveries.claimDue(10, MARGIN)).as("never due again").isEmpty();
    }

    @Test
    void failedDeliveryKeepsTheStatusOfTheAnswer() {
        Delivery claimed = claim(pendingDelivery());

        deliveries.fail(claimed.id(), 1, 404, null);

        Delivery after = deliveries.findById(claimed.id()).orElseThrow();
        assertThat(after.lastStatus()).isEqualTo(404);
        assertThat(after.lastError()).isNull();
    }

    @Test
    void laterAttemptReplacesWhatTheOneBeforeLeft() {
        Delivery first = claim(pendingDelivery());
        deliveries.retryLater(first.id(), 1, null, "Connection refused", Duration.ZERO);
        Delivery second = deliveries.claimDue(10, MARGIN).getFirst();
        deliveries.retryLater(second.id(), 2, 502, null, Duration.ZERO);
        assertThat(deliveries.findById(first.id()).orElseThrow().lastError())
                .as("the answer of the second attempt is not an error of that kind")
                .isNull();
        Delivery third = deliveries.claimDue(10, MARGIN).getFirst();

        assertThat(deliveries.succeed(third.id(), 3, 200)).isTrue();

        Delivery after = deliveries.findById(first.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.attemptCount()).isEqualTo(3);
        assertThat(after.lastStatus()).isEqualTo(200);
        assertThat(after.lastError()).isNull();
    }

    @Test
    void resultOfAnOlderClaimChangesNothing() {
        Delivery first = claim(pendingDelivery());
        // The first claim runs out, the delivery goes back in the queue and is claimed again.
        jdbc.sql("UPDATE deliveries SET state = 'RETRYING', next_attempt_at = now() WHERE id = ?")
                .param(first.id())
                .update();
        Delivery second = deliveries.claimDue(10, MARGIN).getFirst();
        assertThat(second.attemptCount()).isEqualTo(2);

        assertThat(deliveries.succeed(first.id(), 1, 200)).isFalse();
        assertThat(deliveries.retryLater(first.id(), 1, 503, null, Duration.ZERO)).isFalse();
        assertThat(deliveries.fail(first.id(), 1, 404, null)).isFalse();

        assertThat(deliveries.findById(first.id())).contains(second);
    }

    @Test
    void resultWithAnAttemptNumberFromTheFutureChangesNothing() {
        Delivery claimed = claim(pendingDelivery());

        assertThat(deliveries.succeed(claimed.id(), 2, 200)).isFalse();

        assertThat(deliveries.findById(claimed.id())).contains(claimed);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"PENDING", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED"})
    void resultForADeliveryThatIsNotInFlightChangesNothing(DeliveryState state) {
        Delivery delivery = pendingDelivery();
        jdbc.sql("UPDATE deliveries SET state = ?, attempt_count = 1 WHERE id = ?")
                .params(state.name(), delivery.id())
                .update();
        Delivery before = deliveries.findById(delivery.id()).orElseThrow();

        assertThat(deliveries.succeed(delivery.id(), 1, 200)).isFalse();
        assertThat(deliveries.retryLater(delivery.id(), 1, 503, null, Duration.ZERO)).isFalse();
        assertThat(deliveries.fail(delivery.id(), 1, 404, null)).isFalse();

        assertThat(deliveries.findById(delivery.id())).contains(before);
    }

    @Test
    void resultIsStoredOnce() {
        Delivery claimed = claim(pendingDelivery());

        assertThat(deliveries.fail(claimed.id(), 1, 404, null)).isTrue();
        assertThat(deliveries.succeed(claimed.id(), 1, 200)).isFalse();

        assertThat(deliveries.findById(claimed.id()).orElseThrow().state())
                .isEqualTo(DeliveryState.FAILED);
    }

    @Test
    void resultForAnUnknownDeliveryReturnsFalse() {
        UUID unknown = UUID.randomUUID();

        assertThat(deliveries.succeed(unknown, 1, 200)).isFalse();
        assertThat(deliveries.retryLater(unknown, 1, 503, null, Duration.ZERO)).isFalse();
        assertThat(deliveries.fail(unknown, 1, 404, null)).isFalse();
    }

    @Test
    void resultOfOneDeliveryDoesNotTouchAnother() {
        Delivery one = pendingDelivery();
        Delivery other = pendingDelivery();
        deliveries.claimDue(10, MARGIN);
        Delivery otherClaimed = deliveries.findById(other.id()).orElseThrow();

        deliveries.succeed(one.id(), 1, 200);

        assertThat(deliveries.findById(other.id())).contains(otherClaimed);
    }

    @Test
    void lockIfPresentSaysWhetherTheDeliveryExists() {
        Delivery delivery = pendingDelivery();

        assertThat(deliveries.lockIfPresent(delivery.id())).isTrue();
        assertThat(deliveries.lockIfPresent(UUID.randomUUID())).isFalse();
    }

    /** A pending delivery, due now. */
    private Delivery pendingDelivery() {
        Source source = data.source("s-" + UUID.randomUUID());
        return data.delivery(data.event(source), data.connection(source, data.destination()));
    }

    private Delivery claim(Delivery delivery) {
        Delivery claimed = deliveries.claimDue(10, MARGIN).getFirst();
        assertThat(claimed.id()).isEqualTo(delivery.id());
        return claimed;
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
