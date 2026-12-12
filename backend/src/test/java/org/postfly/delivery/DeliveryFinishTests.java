package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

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

    @Autowired private EntityManager entityManager;

    @Test
    void succeededDeliveryIsDoneAndKeepsTheStatusOfTheAnswer() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.getId());

        assertThat(deliveries.succeed(claimed.getId(), 1, 204)).isTrue();

        Delivery after = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.getLastStatus()).isEqualTo(204);
        assertThat(after.getLastError()).isNull();
        assertThat(after.getAttemptCount()).isEqualTo(1);
        assertThat(after.getNextAttemptAt()).isNull();
        assertThat(after.getLockedUntil()).isNull();
        assertThat(after.getUpdatedAt()).isEqualTo(databaseNow());
        assertThat(after.getCreatedAt()).isBefore(after.getUpdatedAt());
        assertThat(claimDue(10, MARGIN)).as("never due again").isEmpty();
    }

    @Test
    void deliveryToRetryIsDueAfterTheDelay() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.getId());

        assertThat(deliveries.retryLater(claimed.getId(), 1, 503, null, Duration.ofMillis(12_500)))
                .isTrue();

        Delivery after = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getNextAttemptAt()).isEqualTo(databaseNow().plusMillis(12_500));
        assertThat(after.getLastStatus()).isEqualTo(503);
        assertThat(after.getLastError()).isNull();
        assertThat(after.getAttemptCount()).isEqualTo(1);
        assertThat(after.getLockedUntil()).isNull();
        assertThat(after.getUpdatedAt()).isEqualTo(databaseNow());
        assertThat(claimDue(10, MARGIN)).as("not due yet").isEmpty();
    }

    @Test
    void deliveryToRetryKeepsTheErrorWhenThereWasNoAnswer() {
        Delivery claimed = claim(pendingDelivery());

        deliveries.retryLater(claimed.getId(), 1, null, "Timed out after 10000 ms", Duration.ZERO);

        Delivery after = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getLastStatus()).isNull();
        assertThat(after.getLastError()).isEqualTo("Timed out after 10000 ms");
    }

    @Test
    void deliveryToRetryWithoutADelayIsClaimedAgainAsTheNextAttempt() {
        Delivery claimed = claim(pendingDelivery());
        deliveries.retryLater(claimed.getId(), 1, 503, null, Duration.ZERO);

        Delivery again = claimDue(10, MARGIN).getFirst();

        assertThat(again.getId()).isEqualTo(claimed.getId());
        assertThat(again.getAttemptCount()).isEqualTo(2);
        assertThat(again.getState()).isEqualTo(DeliveryState.IN_FLIGHT);
    }

    @Test
    void failedDeliveryIsDoneAndKeepsWhatWentWrong() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.getId());

        assertThat(deliveries.fail(claimed.getId(), 1, null, "The address is blocked")).isTrue();

        Delivery after = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(after.getLastStatus()).isNull();
        assertThat(after.getLastError()).isEqualTo("The address is blocked");
        assertThat(after.getAttemptCount()).isEqualTo(1);
        assertThat(after.getNextAttemptAt()).isNull();
        assertThat(after.getLockedUntil()).isNull();
        assertThat(after.getUpdatedAt()).isEqualTo(databaseNow());
        assertThat(claimDue(10, MARGIN)).as("never due again").isEmpty();
    }

    @Test
    void failedDeliveryKeepsTheStatusOfTheAnswer() {
        Delivery claimed = claim(pendingDelivery());

        deliveries.fail(claimed.getId(), 1, 404, null);

        Delivery after = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(after.getLastStatus()).isEqualTo(404);
        assertThat(after.getLastError()).isNull();
    }

    @Test
    void laterAttemptReplacesWhatTheOneBeforeLeft() {
        Delivery first = claim(pendingDelivery());
        deliveries.retryLater(first.getId(), 1, null, "Connection refused", Duration.ZERO);
        Delivery second = claimDue(10, MARGIN).getFirst();
        deliveries.retryLater(second.getId(), 2, 502, null, Duration.ZERO);
        assertThat(deliveries.findById(first.getId()).orElseThrow().getLastError())
                .as("the answer of the second attempt is not an error of that kind")
                .isNull();
        Delivery third = claimDue(10, MARGIN).getFirst();
        deliveries.retryLater(third.getId(), 3, null, "Timed out", Duration.ZERO);
        assertThat(deliveries.findById(first.getId()).orElseThrow().getLastStatus())
                .as("the third attempt got no answer, so there is no status of it")
                .isNull();
        Delivery fourth = claimDue(10, MARGIN).getFirst();

        assertThat(deliveries.succeed(fourth.getId(), 4, 200)).isTrue();

        Delivery after = deliveries.findById(first.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.getAttemptCount()).isEqualTo(4);
        assertThat(after.getLastStatus()).isEqualTo(200);
        assertThat(after.getLastError()).isNull();
    }

    @Test
    void resultOfAnOlderClaimChangesNothing() {
        Delivery first = claim(pendingDelivery());
        // The first claim runs out, the delivery goes back in the queue and is claimed again.
        jdbc.sql("UPDATE deliveries SET state = 'RETRYING', next_attempt_at = now() WHERE id = ?")
                .param(first.getId())
                .update();
        Delivery second = claimDue(10, MARGIN).getFirst();
        assertThat(second.getAttemptCount()).isEqualTo(2);
        Map<String, Object> secondClaim = data.deliveryRow(first.getId());

        assertThat(deliveries.succeed(first.getId(), 1, 200)).isFalse();
        assertThat(deliveries.retryLater(first.getId(), 1, 503, null, Duration.ZERO)).isFalse();
        assertThat(deliveries.fail(first.getId(), 1, 404, null)).isFalse();

        assertThat(data.deliveryRow(first.getId())).isEqualTo(secondClaim);
    }

    @Test
    void resultWithAnAttemptNumberFromTheFutureChangesNothing() {
        Delivery claimed = claim(pendingDelivery());
        Map<String, Object> before = data.deliveryRow(claimed.getId());

        assertThat(deliveries.succeed(claimed.getId(), 2, 200)).isFalse();

        assertThat(data.deliveryRow(claimed.getId())).isEqualTo(before);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"PENDING", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED"})
    void resultForADeliveryThatIsNotInFlightChangesNothing(DeliveryState state) {
        Delivery delivery = pendingDelivery();
        jdbc.sql("UPDATE deliveries SET state = ?, attempt_count = 1 WHERE id = ?")
                .params(state.name(), delivery.getId())
                .update();
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(deliveries.succeed(delivery.getId(), 1, 200)).isFalse();
        assertThat(deliveries.retryLater(delivery.getId(), 1, 503, null, Duration.ZERO)).isFalse();
        assertThat(deliveries.fail(delivery.getId(), 1, 404, null)).isFalse();

        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    @Test
    void resultIsStoredOnce() {
        Delivery claimed = claim(pendingDelivery());

        assertThat(deliveries.fail(claimed.getId(), 1, 404, null)).isTrue();
        assertThat(deliveries.succeed(claimed.getId(), 1, 200)).isFalse();

        assertThat(deliveries.findById(claimed.getId()).orElseThrow().getState())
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
        claimDue(10, MARGIN);
        Map<String, Object> otherClaimed = data.deliveryRow(other.getId());

        deliveries.succeed(one.getId(), 1, 200);

        assertThat(data.deliveryRow(other.getId())).isEqualTo(otherClaimed);
    }

    @Test
    void lockIfPresentSaysWhetherTheDeliveryExists() {
        Delivery delivery = pendingDelivery();

        assertThat(deliveries.lockIfPresent(delivery.getId())).isTrue();
        assertThat(deliveries.lockIfPresent(UUID.randomUUID())).isFalse();
    }

    /** A pending delivery, due now. */
    private Delivery pendingDelivery() {
        Source source = data.source("s-" + UUID.randomUUID());
        return data.delivery(data.event(source), data.connection(source, data.destination()));
    }

    private Delivery claim(Delivery delivery) {
        Delivery claimed = claimDue(10, MARGIN).getFirst();
        assertThat(claimed.getId()).isEqualTo(delivery.getId());
        return claimed;
    }

    /**
     * Claims as a worker does: with nothing that Hibernate has read before. A delivery that this
     * test's transaction has already read would come back as it was read then.
     */
    private List<Delivery> claimDue(int limit, Duration leaseMargin) {
        entityManager.clear();
        return deliveries.claimDue(limit, leaseMargin, Map.of());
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
