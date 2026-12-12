package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManagerFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.delivery.AttemptRecorder.Recording;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The recorder stores the attempt and the delivery's new state together or not at all. That shows
 * only with real commits and rollbacks, so these tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class AttemptRecorderAtomicityTests {

    @Autowired private AttemptRecorder recorder;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManagerFactory entityManagerFactory;

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void attemptAndNewStateAreCommittedTogether() {
        Delivery claimed = claimedDelivery();

        Recording recording =
                recorder.record(
                        claimed,
                        new AttemptResult.Response(200, List.of(), "ok", 9),
                        new DeliveryOutcome.Succeeded());

        assertThat(recording).isEqualTo(Recording.STORED);
        assertThat(attempts.findByDeliveryId(claimed.getId())).hasSize(1);
        assertThat(deliveries.findById(claimed.getId()).orElseThrow().getState())
                .isEqualTo(DeliveryState.SUCCEEDED);
    }

    /**
     * A worker records every attempt it makes, so what recording costs is paid for every delivery.
     * It is two statements: the new state of the delivery, and the attempt.
     */
    @Test
    void recordingTakesTwoStatements() {
        Delivery claimed = claimedDelivery();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();

            recorder.record(
                    claimed,
                    new AttemptResult.Response(200, List.of(), "ok", 9),
                    new DeliveryOutcome.Succeeded());

            assertThat(statistics.getPrepareStatementCount()).isEqualTo(2);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @Test
    void deliveryStaysClaimedWhenTheAttemptCannotBeStored() {
        Delivery claimed = claimedDelivery();
        Map<String, Object> inFlight = data.deliveryRow(claimed.getId());
        assertThat(inFlight).containsEntry("state", "IN_FLIGHT");

        refuseAttempts();
        try {
            assertThatThrownBy(() ->
                            recorder.record(
                                    claimed,
                                    new AttemptResult.Response(200, List.of(), "ok", 9),
                                    new DeliveryOutcome.Succeeded()))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            acceptAttemptsAgain();
        }

        assertThat(attempts.findByDeliveryId(claimed.getId())).isEmpty();
        assertThat(data.deliveryRow(claimed.getId()))
                .as("still in flight, so that it is sent again once the claim runs out")
                .isEqualTo(inFlight);
    }

    private Delivery claimedDelivery() {
        Source source = data.source("orders");
        data.delivery(data.event(source), data.connection(source, data.destination()));
        return deliveries.claimDue(1, Duration.ofSeconds(30), Map.of()).getFirst();
    }

    /** Makes the database refuse new attempts, as a failure after the delivery's update would. */
    private void refuseAttempts() {
        jdbc.sql(
                        """
                        CREATE FUNCTION refuse_attempt() RETURNS trigger
                        LANGUAGE plpgsql AS $$
                        BEGIN
                            RAISE EXCEPTION 'refused in this test';
                        END
                        $$
                        """)
                .update();
        jdbc.sql(
                        """
                        CREATE TRIGGER refuse_attempt BEFORE INSERT ON delivery_attempts
                        FOR EACH ROW EXECUTE FUNCTION refuse_attempt()
                        """)
                .update();
    }

    private void acceptAttemptsAgain() {
        jdbc.sql("DROP TRIGGER IF EXISTS refuse_attempt ON delivery_attempts").update();
        jdbc.sql("DROP FUNCTION IF EXISTS refuse_attempt()").update();
    }
}
