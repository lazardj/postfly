package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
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

    @Autowired private EntityManager entityManager;

    @Test
    void pendingDeliveryIsDueAtOnce() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Event event = data.event(source);

        UUID id =
                deliveries.insert(
                        new NewDelivery(
                                event.getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                DeliveryOrigin.INGEST,
                                null));

        Delivery delivery = find(id);
        assertThat(delivery.getId()).isEqualTo(id);
        assertThat(id.version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(delivery.getEvent().getId()).isEqualTo(event.getId());
        assertThat(delivery.getConnection().getId()).isEqualTo(connection.getId());
        assertThat(delivery.getDestination().getId())
                .isEqualTo(connection.getDestination().getId());
        assertThat(delivery.getState()).isEqualTo(DeliveryState.PENDING);
        assertThat(delivery.getOrigin()).isEqualTo(DeliveryOrigin.INGEST);
        assertThat(delivery.getReplayOf()).isNull();
        assertThat(delivery.getAttemptCount()).isZero();
        assertThat(delivery.getNextAttemptAt())
                .as("due by the database clock")
                .isEqualTo(databaseNow());
        assertThat(delivery.getLockedUntil()).isNull();
        assertThat(delivery.getLastStatus()).isNull();
        assertThat(delivery.getLastError()).isNull();
        assertThat(delivery.getCreatedAt()).isEqualTo(databaseNow());
        assertThat(delivery.getUpdatedAt()).isEqualTo(delivery.getCreatedAt());
    }

    @Test
    void filteredDeliveryIsNeverDue() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());

        UUID id =
                deliveries.insert(
                        new NewDelivery(
                                data.event(source).getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.FILTERED,
                                DeliveryOrigin.INGEST,
                                null));

        Delivery delivery = find(id);
        assertThat(delivery.getState()).isEqualTo(DeliveryState.FILTERED);
        assertThat(delivery.getNextAttemptAt()).isNull();
    }

    @ParameterizedTest
    @EnumSource(
            value = DeliveryOrigin.class,
            names = {"REPLAY", "MANUAL_RETRY"})
    void replayAndManualRetryPointAtTheOriginalDelivery(DeliveryOrigin origin) {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Delivery original = data.delivery(data.event(source), connection);

        UUID id =
                deliveries.insert(
                        new NewDelivery(
                                original.getEvent().getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                origin,
                                original.getId()));

        Delivery found = find(id);
        assertThat(found.getOrigin()).isEqualTo(origin);
        assertThat(found.getReplayOf().getId()).isEqualTo(original.getId());
        assertThat(found.getAttemptCount()).as("a fresh attempt budget").isZero();
    }

    @ParameterizedTest
    @EnumSource(DeliveryOrigin.class)
    void everyOriginIsStoredAsItsValueAndReadBack(DeliveryOrigin origin) {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());

        UUID id =
                deliveries.insert(
                        new NewDelivery(
                                data.event(source).getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                origin,
                                null));

        assertThat(
                        jdbc.sql("SELECT origin FROM deliveries WHERE id = ?")
                                .param(id)
                                .query(String.class)
                                .single())
                .isEqualTo(origin.dbValue());
        assertThat(find(id).getOrigin()).isEqualTo(origin);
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
                        nextAttemptAt.atOffset(ZoneOffset.UTC),
                        lockedUntil.atOffset(ZoneOffset.UTC),
                        delivery.getId())
                .update();

        Delivery found = find(delivery.getId());

        assertThat(found.getState()).isEqualTo(DeliveryState.IN_FLIGHT);
        assertThat(found.getAttemptCount()).isEqualTo(3);
        assertThat(found.getNextAttemptAt()).isEqualTo(nextAttemptAt);
        assertThat(found.getLockedUntil()).isEqualTo(lockedUntil);
        assertThat(found.getLastStatus()).isEqualTo(503);
        assertThat(found.getLastError()).isEqualTo("HTTP 503");
    }

    @ParameterizedTest
    @EnumSource(DeliveryState.class)
    void readsEveryState(DeliveryState state) {
        Source source = data.source("orders");
        Delivery delivery =
                data.delivery(data.event(source), data.connection(source, data.destination()));
        jdbc.sql("UPDATE deliveries SET state = ? WHERE id = ?")
                .params(state.name(), delivery.getId())
                .update();

        assertThat(find(delivery.getId()).getState()).isEqualTo(state);
    }

    /**
     * A worker reads many deliveries and needs only the ids of what they belong to. Reading a
     * delivery must not fetch its event, with the body, or anything else along with it.
     */
    @Test
    void whatADeliveryBelongsToIsLoadedOnlyWhenItIsRead() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        Event event = data.event(source);
        Delivery original = data.delivery(event, connection);
        UUID id =
                deliveries.insert(
                        new NewDelivery(
                                event.getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                DeliveryOrigin.REPLAY,
                                original.getId()));

        Delivery found = find(id);

        assertThat(found.getEvent().getId()).isEqualTo(event.getId());
        assertThat(found.getConnection().getId()).isEqualTo(connection.getId());
        assertThat(found.getDestination().getId()).isEqualTo(connection.getDestination().getId());
        assertThat(found.getReplayOf().getId()).isEqualTo(original.getId());
        assertThat(Hibernate.isInitialized(found.getEvent())).isFalse();
        assertThat(Hibernate.isInitialized(found.getConnection())).isFalse();
        assertThat(Hibernate.isInitialized(found.getDestination())).isFalse();
        assertThat(Hibernate.isInitialized(found.getReplayOf())).isFalse();
        assertThat(found.getEvent().getPath()).as("loaded now").isEqualTo("/in/orders");
        assertThat(found.getReplayOf().getOrigin()).isEqualTo(DeliveryOrigin.INGEST);
    }

    @Test
    void findsTheDeliveriesOfOneEventOldestFirst() {
        Source source = data.source("orders");
        Connection toBilling = data.connection(source, data.destination());
        Connection toShipping = data.connection(source, data.destination());
        Event event = data.event(source);
        UUID first = data.delivery(event, toBilling).getId();
        UUID second = data.delivery(event, toShipping).getId();
        UUID third = data.delivery(event, toBilling).getId();
        data.delivery(data.event(source), toBilling);
        data.storeDeliveriesAgainNewestFirst(List.of(first, second, third));
        entityManager.clear();

        assertThat(deliveries.findByEventIdOrderById(event.getId()))
                .extracting(Delivery::getId)
                .containsExactly(first, second, third);
        assertThat(deliveries.findByEventIdOrderById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void findsNothingForAnUnknownId() {
        assertThat(deliveries.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void deliveryOfAnUnknownEventIsRefused() {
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

    /** Reads the delivery from the database, and not from what the test already holds. */
    private Delivery find(UUID id) {
        entityManager.clear();
        return deliveries.findById(id).orElseThrow();
    }

    /** The database's now(), which stays the same for the whole test transaction. */
    private Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
