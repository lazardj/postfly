package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Putting deliveries back in the queue whose claim has run out, because whoever claimed them was
 * stopped or failed before it stored a result.
 */
@IntegrationTest
@Transactional
class DeliveryPutBackTests {

    private static final Duration MARGIN = Duration.ofSeconds(30);

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void deliveryWhoseClaimHasRunOutIsDueAgainAtOnce() {
        Delivery claimed = claim(pendingDelivery());
        backdate(claimed.getId());
        data.letTheClaimRunOut(claimed.getId());

        assertThat(deliveries.putBackAbandoned()).isEqualTo(1);

        Delivery after = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getNextAttemptAt()).isEqualTo(databaseNow());
        assertThat(after.getLockedUntil()).isNull();
        assertThat(after.getAttemptCount()).as("the attempt that was cut off counts").isEqualTo(1);
        assertThat(after.getLastStatus()).isNull();
        assertThat(after.getLastError())
                .isEqualTo(
                        "The attempt was cut off: Postfly stopped or failed before it could store"
                                + " a result. The destination may have received the request.");
        assertThat(after.getUpdatedAt()).isEqualTo(databaseNow());
        assertThat(after.getCreatedAt()).isBefore(after.getUpdatedAt());
    }

    @Test
    void deliveryWhoseClaimStillHoldsIsLeftAlone() {
        Delivery claimed = claim(pendingDelivery());
        assertThat(claimed.getLockedUntil()).isEqualTo(databaseNow().plusSeconds(40));
        Map<String, Object> before = data.deliveryRow(claimed.getId());

        assertThat(deliveries.putBackAbandoned()).isZero();

        assertThat(data.deliveryRow(claimed.getId())).isEqualTo(before);
    }

    @Test
    void claimHoldsUntilTheMomentThatItNames() {
        Delivery claimed = claim(pendingDelivery());
        jdbc.sql("UPDATE deliveries SET locked_until = now() WHERE id = ?")
                .param(claimed.getId())
                .update();

        assertThat(deliveries.putBackAbandoned()).as("it runs out after that moment").isZero();

        assertThat(state(claimed.getId())).isEqualTo(DeliveryState.IN_FLIGHT);
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"PENDING", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED"})
    void deliveryThatIsNotInFlightIsLeftAlone(DeliveryState state) {
        Delivery delivery = pendingDelivery();
        // No delivery in one of these states has such a time. If one ever does, it stays put.
        jdbc.sql(
                        """
                        UPDATE deliveries SET state = ?, locked_until = now() - interval '1 hour'
                        WHERE id = ?
                        """)
                .params(state.name(), delivery.getId())
                .update();
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        assertThat(deliveries.putBackAbandoned()).isZero();

        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
    }

    @Test
    void everyAbandonedDeliveryIsPutBackAndNoOther() {
        List<UUID> abandoned = new ArrayList<>();
        List<UUID> held = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            (i < 3 ? abandoned : held).add(pendingDelivery().getId());
        }
        assertThat(claimDue(10)).hasSize(5);
        abandoned.forEach(data::letTheClaimRunOut);

        assertThat(deliveries.putBackAbandoned()).isEqualTo(3);

        assertThat(abandoned).extracting(this::state).containsOnly(DeliveryState.RETRYING);
        assertThat(held).extracting(this::state).containsOnly(DeliveryState.IN_FLIGHT);
        assertThat(deliveries.putBackAbandoned()).as("nothing is left to put back").isZero();
    }

    @Test
    void deliveryThatWasPutBackIsClaimedAgainAsTheNextAttempt() {
        Delivery first = claim(pendingDelivery());
        data.letTheClaimRunOut(first.getId());
        deliveries.putBackAbandoned();

        Delivery again = claimDue(10).getFirst();

        assertThat(again.getId()).isEqualTo(first.getId());
        assertThat(again.getAttemptCount()).isEqualTo(2);
        assertThat(again.getState()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(again.getLockedUntil()).isEqualTo(databaseNow().plusSeconds(40));
    }

    @Test
    void resultOfTheAttemptThatWasCutOffChangesNothingAfterwards() {
        Delivery first = claim(pendingDelivery());
        data.letTheClaimRunOut(first.getId());
        deliveries.putBackAbandoned();
        Map<String, Object> putBack = data.deliveryRow(first.getId());

        assertThat(deliveries.succeed(first.getId(), 1, 200)).isFalse();
        assertThat(deliveries.retryLater(first.getId(), 1, 503, null, Duration.ZERO)).isFalse();
        assertThat(deliveries.fail(first.getId(), 1, 404, null)).isFalse();

        assertThat(data.deliveryRow(first.getId())).isEqualTo(putBack);
    }

    @Test
    void whatTheAttemptBeforeLeftGivesWayToWhatWentWrongNow() {
        Delivery first = claim(pendingDelivery());
        deliveries.retryLater(first.getId(), 1, 503, null, Duration.ZERO);
        Delivery second = claimDue(10).getFirst();
        data.letTheClaimRunOut(second.getId());

        deliveries.putBackAbandoned();

        Delivery after = deliveries.findById(first.getId()).orElseThrow();
        assertThat(after.getAttemptCount()).isEqualTo(2);
        assertThat(after.getLastStatus())
                .as("the 503 was the answer to the first attempt, and the second has none")
                .isNull();
        assertThat(after.getLastError()).isEqualTo(DeliveryRepository.ATTEMPT_CUT_OFF);
    }

    @Test
    void nextAttemptThatEndsReplacesWhatWentWrong() {
        Delivery first = claim(pendingDelivery());
        data.letTheClaimRunOut(first.getId());
        deliveries.putBackAbandoned();
        claimDue(10);

        assertThat(deliveries.succeed(first.getId(), 2, 200)).isTrue();

        Delivery after = deliveries.findById(first.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.getLastStatus()).isEqualTo(200);
        assertThat(after.getLastError()).isNull();
    }

    /** A pause keeps a delivery from being sent. It does not keep it claimed. */
    @Test
    void abandonedDeliveryToAPausedDestinationIsPutBackAndWaitsThere() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        Delivery claimed = claim(data.delivery(data.event(source), connect(source, destination)));
        destination.setPaused(true);
        destinations.saveAndFlush(destination);
        data.letTheClaimRunOut(claimed.getId());

        assertThat(deliveries.putBackAbandoned()).isEqualTo(1);

        assertThat(state(claimed.getId())).isEqualTo(DeliveryState.RETRYING);
        assertThat(claimDue(10)).as("until the destination is resumed").isEmpty();
    }

    /** A pending delivery, due now. */
    private Delivery pendingDelivery() {
        Source source = data.source("s-" + UUID.randomUUID());
        return data.delivery(data.event(source), connect(source, data.destination()));
    }

    private Connection connect(Source source, Destination destination) {
        return data.connection(source, destination);
    }

    private Delivery claim(Delivery delivery) {
        Delivery claimed = claimDue(10).getFirst();
        assertThat(claimed.getId()).isEqualTo(delivery.getId());
        return claimed;
    }

    /**
     * Claims as a worker does: with nothing that Hibernate has read before. A delivery that this
     * test's transaction has already read would come back as it was read then.
     */
    private List<Delivery> claimDue(int limit) {
        entityManager.clear();
        return deliveries.claimDue(limit, MARGIN, Map.of());
    }

    private DeliveryState state(UUID id) {
        entityManager.clear();
        return deliveries.findById(id).orElseThrow().getState();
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
