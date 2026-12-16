package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.common.RedactedHeaders.HeaderView;
import org.postfly.connections.Connection;
import org.postfly.events.Event;
import org.postfly.events.EventDeliveries;
import org.postfly.events.EventDeliveries.AttemptView;
import org.postfly.events.EventDeliveries.DeliveryCounts;
import org.postfly.events.EventDeliveries.DeliveryView;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** What the API is told about the deliveries of events: {@link DeliveryHistory}. */
@IntegrationTest
@Transactional
class DeliveryHistoryTests {

    @Autowired private EventDeliveries history;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    private Source source;
    private Connection connection;

    @BeforeEach
    void createSourceAndConnection() {
        source = data.source("orders");
        connection = data.connection(source, data.destination());
    }

    // The states

    @Test
    void statesAreTheOnesOfADeliveryInTheOrderOfItsLife() {
        assertThat(history.states())
                .containsExactly(
                        "PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED");
        assertThat(history.states())
                .isEqualTo(Arrays.stream(DeliveryState.values()).map(Enum::name).toList());
    }

    // The counts

    @Test
    void eventsAreCountedByTheStatesOfTheirDeliveries() {
        UUID busy = data.event(source).getId();
        delivery(busy, "PENDING");
        delivery(busy, "IN_FLIGHT");
        delivery(busy, "RETRYING");
        delivery(busy, "RETRYING");
        delivery(busy, "SUCCEEDED");
        delivery(busy, "SUCCEEDED");
        delivery(busy, "SUCCEEDED");
        delivery(busy, "FAILED");
        delivery(busy, "FAILED");
        delivery(busy, "FAILED");
        delivery(busy, "FAILED");
        delivery(busy, "FILTERED");
        delivery(busy, "FILTERED");
        delivery(busy, "FILTERED");
        delivery(busy, "FILTERED");
        delivery(busy, "FILTERED");
        UUID done = data.event(source).getId();
        delivery(done, "SUCCEEDED");
        UUID quiet = data.event(source).getId();
        UUID notAskedFor = data.event(source).getId();
        delivery(notAskedFor, "FAILED");

        Map<UUID, DeliveryCounts> counts = history.countsOf(List.of(quiet, busy, done));

        assertThat(counts)
                .containsOnlyKeys(busy, done)
                .containsEntry(busy, new DeliveryCounts(16, 1, 1, 2, 3, 4, 5))
                .containsEntry(done, new DeliveryCounts(1, 0, 0, 0, 1, 0, 0));
    }

    @ParameterizedTest
    @EnumSource(DeliveryState.class)
    void deliveryIsCountedForItsStateAndForNoOther(DeliveryState state) {
        UUID event = data.event(source).getId();
        delivery(event, state.name());

        DeliveryCounts counts = history.countsOf(List.of(event)).get(event);

        assertThat(counts.total()).isEqualTo(1);
        assertThat(counts.pending()).isEqualTo(state == DeliveryState.PENDING ? 1 : 0);
        assertThat(counts.inFlight()).isEqualTo(state == DeliveryState.IN_FLIGHT ? 1 : 0);
        assertThat(counts.retrying()).isEqualTo(state == DeliveryState.RETRYING ? 1 : 0);
        assertThat(counts.succeeded()).isEqualTo(state == DeliveryState.SUCCEEDED ? 1 : 0);
        assertThat(counts.failed()).isEqualTo(state == DeliveryState.FAILED ? 1 : 0);
        assertThat(counts.filtered()).isEqualTo(state == DeliveryState.FILTERED ? 1 : 0);
    }

    @Test
    void thereAreNoCountsForNoEventsAndForEventsThatAreNotThere() {
        UUID event = data.event(source).getId();
        delivery(event, "FAILED");

        assertThat(history.countsOf(List.of())).isEmpty();
        assertThat(history.countsOf(List.of(UUID.randomUUID()))).isEmpty();
        assertThat(history.countsOf(List.of(source.getId()))).isEmpty();
    }

    @Test
    void countsOfAnEventWithoutADeliveryAreAllZero() {
        assertThat(DeliveryCounts.NONE).isEqualTo(new DeliveryCounts(0, 0, 0, 0, 0, 0, 0));
    }

    // The deliveries of an event

    @Test
    void deliveryIsShownWithEveryFieldThatTheApiHas() {
        Event event = data.event(source);
        UUID first = data.delivery(event, connection).getId();
        UUID id = data.delivery(event, connection).getId();
        Instant nextAttemptAt = Instant.parse("2026-03-04T05:06:07.123456Z");
        Instant createdAt = Instant.parse("2026-03-04T05:00:00.000001Z");
        Instant updatedAt = Instant.parse("2026-03-04T05:05:05.5Z");
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET state = 'RETRYING', origin = 'manual_retry', replay_of = ?,
                            attempt_count = 3, next_attempt_at = ?, locked_until = now(),
                            last_status = 503, last_error = 'HTTP 503', created_at = ?,
                            updated_at = ?
                        WHERE id = ?
                        """)
                .params(
                        first,
                        nextAttemptAt.atOffset(ZoneOffset.UTC),
                        createdAt.atOffset(ZoneOffset.UTC),
                        updatedAt.atOffset(ZoneOffset.UTC),
                        id)
                .update();
        entityManager.clear();

        List<DeliveryView> shown = history.of(event.getId());

        assertThat(shown).hasSize(2);
        assertThat(shown.getLast())
                .isEqualTo(
                        new DeliveryView(
                                id,
                                connection.getId(),
                                connection.getDestination().getId(),
                                "RETRYING",
                                "manual_retry",
                                first,
                                3,
                                nextAttemptAt,
                                503,
                                "HTTP 503",
                                createdAt,
                                updatedAt,
                                List.of()));
    }

    @Test
    void deliveryThatWasNeverTriedIsShownWithoutWhatAnAttemptGives() {
        Event event = data.event(source);
        Delivery delivery = data.delivery(event, connection);
        entityManager.clear();

        DeliveryView shown = history.of(event.getId()).getFirst();

        assertThat(shown.id()).isEqualTo(delivery.getId());
        assertThat(shown.state()).isEqualTo("PENDING");
        assertThat(shown.origin()).isEqualTo("ingest");
        assertThat(shown.replayOf()).isNull();
        assertThat(shown.attemptCount()).isZero();
        assertThat(shown.nextAttemptAt()).isEqualTo(databaseNow());
        assertThat(shown.lastStatus()).isNull();
        assertThat(shown.lastError()).isNull();
        assertThat(shown.createdAt()).isEqualTo(databaseNow());
        assertThat(shown.updatedAt()).isEqualTo(databaseNow());
        assertThat(shown.attempts()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(DeliveryOrigin.class)
    void originIsShownAsItIsStored(DeliveryOrigin origin) {
        Event event = data.event(source);
        UUID id = data.delivery(event, connection).getId();
        jdbc.sql("UPDATE deliveries SET origin = ? WHERE id = ?")
                .params(origin.dbValue(), id)
                .update();
        entityManager.clear();

        assertThat(history.of(event.getId()).getFirst().origin()).isEqualTo(origin.dbValue());
    }

    @ParameterizedTest
    @EnumSource(DeliveryState.class)
    void stateIsShownByTheNameThatAListIsAskedForBy(DeliveryState state) {
        Event event = data.event(source);
        delivery(event.getId(), state.name());

        String shown = history.of(event.getId()).getFirst().state();

        assertThat(shown).isEqualTo(state.name());
        assertThat(history.states()).contains(shown);
    }

    @Test
    void deliveriesOfAnEventComeTheOldestFirstAndWithoutThoseOfOtherEvents() {
        Event event = data.event(source);
        Event other = data.event(source);
        UUID first = data.delivery(event, connection).getId();
        data.delivery(other, connection);
        UUID second = data.delivery(event, connection).getId();
        UUID third = data.delivery(event, connection).getId();
        data.storeDeliveriesAgainNewestFirst(List.of(first, second, third));
        entityManager.clear();

        assertThat(history.of(event.getId()))
                .extracting(DeliveryView::id)
                .containsExactly(first, second, third);
    }

    @Test
    void eventWithoutADeliveryAndEventThatIsNotThereHaveNone() {
        Event event = data.event(source);
        data.delivery(data.event(source), connection);

        assertThat(history.of(event.getId())).isEmpty();
        assertThat(history.of(UUID.randomUUID())).isEmpty();
    }

    // The attempts of a delivery

    @Test
    void attemptIsShownWithEveryFieldThatTheApiHas() {
        Event event = data.event(source);
        Delivery delivery = data.delivery(event, connection);
        UUID id =
                attempts.saveAndFlush(
                                new DeliveryAttempt(
                                        delivery,
                                        1,
                                        503,
                                        120,
                                        List.of(
                                                new Header("Retry-After", "30"),
                                                new Header("content-type", "text/plain")),
                                        "try again later ✓",
                                        null))
                        .getId();
        entityManager.clear();

        List<AttemptView> shown = history.of(event.getId()).getFirst().attempts();

        assertThat(shown)
                .containsExactly(
                        new AttemptView(
                                id,
                                1,
                                databaseNow(),
                                503,
                                120,
                                List.of(
                                        new HeaderView("Retry-After", "30", false),
                                        new HeaderView("content-type", "text/plain", false)),
                                "try again later ✓",
                                null));
    }

    @Test
    void attemptWithoutAnAnswerIsShownWithItsErrorAndNoHeaders() {
        Event event = data.event(source);
        Delivery delivery = data.delivery(event, connection);
        attempts.saveAndFlush(
                new DeliveryAttempt(delivery, 1, null, null, null, null, "Blocked address"));
        entityManager.clear();

        AttemptView shown = history.of(event.getId()).getFirst().attempts().getFirst();

        assertThat(shown.statusCode()).isNull();
        assertThat(shown.durationMs()).isNull();
        assertThat(shown.responseHeaders()).as("none, which is not an empty list").isNull();
        assertThat(shown.responseSnippet()).isNull();
        assertThat(shown.error()).isEqualTo("Blocked address");
    }

    @Test
    void answerWithoutHeadersIsShownWithAnEmptyList() {
        Event event = data.event(source);
        Delivery delivery = data.delivery(event, connection);
        attempts.saveAndFlush(new DeliveryAttempt(delivery, 1, 204, 3, List.of(), "", null));
        entityManager.clear();

        AttemptView shown = history.of(event.getId()).getFirst().attempts().getFirst();

        assertThat(shown.responseHeaders()).isEmpty();
        assertThat(shown.responseSnippet()).isEmpty();
    }

    /** What a destination answers can carry a session or a token of its own. */
    @Test
    void headersOfAnAnswerThatCarrySecretsAreShownWithoutTheirValues() {
        Event event = data.event(source);
        Delivery delivery = data.delivery(event, connection);
        attempts.saveAndFlush(
                new DeliveryAttempt(
                        delivery,
                        1,
                        200,
                        12,
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("Set-Cookie", "session=s3cret"),
                                new Header("set-cookie", "other=s3cret-too"),
                                new Header("AUTHORIZATION", "Bearer tok_s3cret"),
                                new Header("X-Request-Id", "req_1")),
                        "{}",
                        null));
        entityManager.clear();

        AttemptView shown = history.of(event.getId()).getFirst().attempts().getFirst();

        assertThat(shown.responseHeaders())
                .containsExactly(
                        new HeaderView("Content-Type", "application/json", false),
                        new HeaderView("Set-Cookie", null, true),
                        new HeaderView("set-cookie", null, true),
                        new HeaderView("AUTHORIZATION", null, true),
                        new HeaderView("X-Request-Id", "req_1", false));
    }

    @Test
    void attemptsAreShownWithTheirOwnDeliveryInTheOrderOfTheirNumbers() {
        Event event = data.event(source);
        Delivery first = data.delivery(event, connection);
        Delivery second = data.delivery(event, connection);
        Delivery untried = data.delivery(event, connection);
        Delivery ofAnotherEvent = data.delivery(data.event(source), connection);
        // Not in the order of their numbers, and those of the two deliveries in turn.
        attempt(second, 2, 502);
        attempt(first, 3, 200);
        attempt(second, 1, 501);
        attempt(first, 1, 500);
        attempt(ofAnotherEvent, 1, 418);
        attempt(first, 2, 503);
        entityManager.clear();

        List<DeliveryView> shown = history.of(event.getId());

        assertThat(shown)
                .extracting(DeliveryView::id)
                .containsExactly(first.getId(), second.getId(), untried.getId());
        assertThat(shown.get(0).attempts())
                .extracting(AttemptView::attemptNumber, AttemptView::statusCode)
                .containsExactly(tuple(1, 500), tuple(2, 503), tuple(3, 200));
        assertThat(shown.get(1).attempts())
                .extracting(AttemptView::attemptNumber, AttemptView::statusCode)
                .containsExactly(tuple(1, 501), tuple(2, 502));
        assertThat(shown.get(2).attempts()).isEmpty();
    }

    @Test
    void attemptsOfSeveralDeliveriesAreFoundInOneReadEachWithItsDelivery() {
        Event event = data.event(source);
        Delivery first = data.delivery(event, connection);
        Delivery second = data.delivery(event, connection);
        Delivery other = data.delivery(data.event(source), connection);
        UUID a = attempt(first, 1, 500);
        UUID b = attempt(second, 1, 501);
        UUID c = attempt(first, 2, 200);
        attempt(other, 1, 418);
        entityManager.clear();

        List<DeliveryAttempt> found =
                attempts.findByDeliveryIds(List.of(second.getId(), first.getId()));

        assertThat(found).extracting(DeliveryAttempt::getId).containsExactly(a, c, b);
        assertThat(found)
                .extracting(attempt -> attempt.getDelivery().getId())
                .containsExactly(first.getId(), first.getId(), second.getId());
        assertThat(attempts.findByDeliveryIds(List.of(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void whatIsShownCannotBeChanged() {
        Event event = data.event(source);
        Delivery delivery = data.delivery(event, connection);
        attempt(delivery, 1, 500);
        entityManager.clear();

        List<DeliveryView> shown = history.of(event.getId());

        assertThat(shown).isUnmodifiable();
        assertThat(shown.getFirst().attempts()).isUnmodifiable();
        assertThat(history.countsOf(List.of(event.getId()))).isUnmodifiable();
        assertThat(history.states()).isUnmodifiable();
    }

    // Helpers

    private void delivery(UUID eventId, String state) {
        jdbc.sql(
                        """
                        INSERT INTO deliveries (event_id, connection_id, destination_id, state)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(eventId, connection.getId(), connection.getDestination().getId(), state)
                .update();
    }

    private UUID attempt(Delivery delivery, int number, int status) {
        return attempts.saveAndFlush(
                        new DeliveryAttempt(delivery, number, status, 20, List.of(), "", null))
                .getId();
    }

    /** The database's now(), which stays the same for the whole test transaction. */
    private Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
