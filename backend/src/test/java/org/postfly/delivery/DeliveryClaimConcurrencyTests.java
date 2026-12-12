package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Claims that are made at the same moment. Every claimer here has its own database session, as the
 * workers of several Postfly instances have, so the rows are committed and cleaned up afterwards.
 */
@IntegrationTest
class DeliveryClaimConcurrencyTests {

    private static final int DELIVERIES = 300;
    private static final int CLAIMERS = 8;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void noDeliveryIsClaimedTwice() throws Exception {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        for (int i = 0; i < DELIVERIES; i++) {
            data.delivery(data.event(source), connection);
        }
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<UUID>>> claimers = new ArrayList<>();

        List<UUID> claimed = new ArrayList<>();
        try (ExecutorService sessions = Executors.newFixedThreadPool(CLAIMERS)) {
            for (int i = 0; i < CLAIMERS; i++) {
                claimers.add(sessions.submit(() -> claimUntilNothingIsDue(start)));
            }
            start.countDown();
            for (Future<List<UUID>> claimer : claimers) {
                claimed.addAll(claimer.get(60, TimeUnit.SECONDS));
            }
        }

        assertThat(claimed).doesNotHaveDuplicates().hasSize(DELIVERIES);
        assertThat(countWhere("state = 'IN_FLIGHT' AND attempt_count = 1")).isEqualTo(DELIVERIES);
    }

    private List<UUID> claimUntilNothingIsDue(CountDownLatch start) throws InterruptedException {
        start.await();
        List<UUID> mine = new ArrayList<>();
        while (true) {
            // Small batches, so that the claimers meet at the same rows many times.
            List<Delivery> batch = deliveries.claimDue(3, Duration.ofMinutes(5), Map.of());
            if (batch.isEmpty()) {
                return mine;
            }
            batch.forEach(delivery -> mine.add(delivery.getId()));
        }
    }

    private long countWhere(String condition) {
        return jdbc.sql("SELECT count(*) FROM deliveries WHERE " + condition)
                .query(Long.class)
                .single();
    }
}
