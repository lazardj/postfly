package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.delivery.FailedCount;
import org.postfly.delivery.WaitingCount;
import org.postfly.stats.Stats.AtDestination;
import org.postfly.stats.Stats.Failed;
import org.postfly.stats.Stats.Queue;

/** How the stats are put together from what the database counts. No database is asked here. */
class StatsServiceTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");
    private static final UUID FIRST = UUID.fromString("0193a6b2-7c1e-7000-8000-00000000000a");
    private static final UUID SECOND = UUID.fromString("0193a6b2-7c1e-7000-8000-00000000000b");

    private final DeliveryRepository deliveries = mock(DeliveryRepository.class);
    private final StatsService stats = new StatsService(deliveries);

    @Test
    void statsHaveWhatTheDatabaseCounted() {
        when(deliveries.countWaitingByState())
                .thenReturn(
                        List.of(
                                new WaitingCount(DeliveryState.RETRYING, 4),
                                new WaitingCount(DeliveryState.PENDING, 3)));
        when(deliveries.countInFlight()).thenReturn(2L);
        when(deliveries.countFailedByDestination())
                .thenReturn(
                        List.of(
                                new FailedCount(SECOND, 5, NOON.minusSeconds(60), NOON),
                                new FailedCount(
                                        FIRST, 1, NOON.plusSeconds(1), NOON.plusSeconds(1))));

        assertThat(stats.now())
                .isEqualTo(
                        new Stats(
                                new Queue(3, 2, 4),
                                new Failed(
                                        6,
                                        List.of(
                                                new AtDestination(
                                                        SECOND, 5, NOON.minusSeconds(60), NOON),
                                                new AtDestination(
                                                        FIRST,
                                                        1,
                                                        NOON.plusSeconds(1),
                                                        NOON.plusSeconds(1))))));
    }

    @Test
    void whatTheDatabaseHasNoRowForCountsZero() {
        when(deliveries.countWaitingByState()).thenReturn(List.of());
        when(deliveries.countInFlight()).thenReturn(0L);
        when(deliveries.countFailedByDestination()).thenReturn(List.of());

        assertThat(stats.now()).isEqualTo(new Stats(new Queue(0, 0, 0), new Failed(0, List.of())));
    }

    @Test
    void stateWithoutARowCountsZeroNextToOneThatHasOne() {
        when(deliveries.countWaitingByState())
                .thenReturn(List.of(new WaitingCount(DeliveryState.RETRYING, 7)));
        when(deliveries.countFailedByDestination()).thenReturn(List.of());

        assertThat(stats.now().queue()).isEqualTo(new Queue(0, 0, 7));
    }

    /** One question after the other, and no more than these three. */
    @Test
    void statsAskTheDatabaseThreeQuestions() {
        when(deliveries.countWaitingByState()).thenReturn(List.of());
        when(deliveries.countFailedByDestination()).thenReturn(List.of());

        stats.now();

        InOrder order = inOrder(deliveries);
        order.verify(deliveries).countWaitingByState();
        order.verify(deliveries).countInFlight();
        order.verify(deliveries).countFailedByDestination();
        verifyNoMoreInteractions(deliveries);
    }
}
