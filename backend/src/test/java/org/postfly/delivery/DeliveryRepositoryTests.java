package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Columns;
import org.postfly.connections.Connection;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class DeliveryRepositoryTests {

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void pendingDeliveryIsDueAtOnce() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Event event = data.event(source);

        Delivery delivery =
                deliveries.insert(
                        new NewDelivery(
                                event.getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                DeliveryOrigin.INGEST,
                                null));

        assertThat(delivery.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(delivery.eventId()).isEqualTo(event.getId());
        assertThat(delivery.connectionId()).isEqualTo(connection.getId());
        assertThat(delivery.destinationId()).isEqualTo(connection.getDestination().getId());
        assertThat(delivery.state()).isEqualTo(DeliveryState.PENDING);
        assertThat(delivery.origin()).isEqualTo(DeliveryOrigin.INGEST);
        assertThat(delivery.replayOf()).isNull();
        assertThat(delivery.attemptCount()).isZero();
        assertThat(delivery.nextAttemptAt())
                .as("due by the database clock")
                .isEqualTo(databaseNow());
        assertThat(delivery.lockedUntil()).isNull();
        assertThat(delivery.lastStatus()).isNull();
        assertThat(delivery.lastError()).isNull();
        assertThat(delivery.createdAt()).isEqualTo(databaseNow());
        assertThat(delivery.updatedAt()).isEqualTo(delivery.createdAt());
        assertThat(deliveries.findById(delivery.id())).contains(delivery);
    }

    @Test
    void filteredDeliveryIsNeverDue() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());

        Delivery delivery =
                deliveries.insert(
                        new NewDelivery(
                                data.event(source).getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.FILTERED,
                                DeliveryOrigin.INGEST,
                                null));

        assertThat(delivery.state()).isEqualTo(DeliveryState.FILTERED);
        assertThat(delivery.nextAttemptAt()).isNull();
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryOrigin.class,
            names = {"REPLAY", "MANUAL_RETRY"})
    void replayAndManualRetryPointAtTheOriginalDelivery(DeliveryOrigin origin) {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Delivery original = data.delivery(data.event(source), connection);

        Delivery repeat =
                deliveries.insert(
                        new NewDelivery(
                                original.eventId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                origin,
                                original.id()));

        Delivery found = deliveries.findById(repeat.id()).orElseThrow();
        assertThat(found.origin()).isEqualTo(origin);
        assertThat(found.replayOf()).isEqualTo(original.id());
        assertThat(found.attemptCount()).as("a fresh attempt budget").isZero();
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryState.class,
            names = {"IN_FLIGHT", "RETRYING", "SUCCEEDED", "FAILED"})
    void newDeliveryCannotStartInAnyOtherState(DeliveryState state) {
        assertThatThrownBy(() ->
                        new NewDelivery(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                state,
                                DeliveryOrigin.INGEST,
                                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A new delivery is PENDING or FILTERED, not " + state);
    }

    @Test
    void readsEveryFieldOfADeliveryInProgress() {
        Source source = data.source("orders");
        Delivery delivery =
                data.delivery(data.event(source), data.connection(source, data.destination()));
        Instant nextAttemptAt = Instant.parse("2026-03-04T05:06:07.123456Z");
        Instant lockedUntil = Instant.parse("2026-03-04T05:07:07.654321Z");
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET state = 'IN_FLIGHT', attempt_count = 3, next_attempt_at = ?,
                            locked_until = ?, last_status = 503, last_error = 'HTTP 503'
                        WHERE id = ?
                        """)
                .params(
                        Columns.timestamptz(nextAttemptAt),
                        Columns.timestamptz(lockedUntil),
                        delivery.id())
                .update();

        Delivery found = deliveries.findById(delivery.id()).orElseThrow();

        assertThat(found.state()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(found.attemptCount()).isEqualTo(3);
        assertThat(found.nextAttemptAt()).isEqualTo(nextAttemptAt);
        assertThat(found.lockedUntil()).isEqualTo(lockedUntil);
        assertThat(found.lastStatus()).isEqualTo(503);
        assertThat(found.lastError()).isEqualTo("HTTP 503");
    }

    @ParameterizedTest
    @EnumSource(DeliveryState.class)
    void readsEveryState(DeliveryState state) {
        Source source = data.source("orders");
        Delivery delivery =
                data.delivery(data.event(source), data.connection(source, data.destination()));
        jdbc.sql("UPDATE deliveries SET state = ? WHERE id = ?")
                .params(state.name(), delivery.id())
                .update();

        assertThat(deliveries.findById(delivery.id()).orElseThrow().state()).isEqualTo(state);
    }

    @Test
    void findByEventIdReturnsThatEventsDeliveriesOldestFirst() {
        Source source = data.source("orders");
        Connection toBilling = data.connection(source, data.destination());
        Connection toShipping = data.connection(source, data.destination());
        Event event = data.event(source);
        Delivery first = data.delivery(event, toBilling);
        Delivery second = data.delivery(event, toShipping);
        data.delivery(data.event(source), toBilling);

        assertThat(deliveries.findByEventId(event.getId())).containsExactly(first, second);
        assertThat(deliveries.findByEventId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void findsNothingForAnUnknownId() {
        assertThat(deliveries.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void insertRejectsAnUnknownEvent() {
        Connection connection = data.connection(data.source("orders"), data.destination());
        NewDelivery delivery =
                new NewDelivery(
                        UUID.randomUUID(),
                        connection.getId(),
                        connection.getDestination().getId(),
                        DeliveryState.PENDING,
                        DeliveryOrigin.INGEST,
                        null);

        assertThatThrownBy(() -> deliveries.insert(delivery))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** The database's now(), which stays the same for the whole test transaction. */
    private Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
