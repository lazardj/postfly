package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class DeliveryAttemptRepositoryTests {

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void savedAttemptIsReadBackWithEveryField() {
        Delivery delivery = delivery("orders");
        List<Header> responseHeaders =
                List.of(
                        new Header("Retry-After", "30"),
                        new Header("Set-Cookie", "a=1"),
                        new Header("Set-Cookie", "b=2"));
        DeliveryAttempt attempt =
                new DeliveryAttempt(
                        delivery, 1, 503, 120, responseHeaders, "try again later ✓", null);

        UUID id = attempts.saveAndFlush(attempt).getId();

        DeliveryAttempt found = reload(id);
        assertThat(found).as("read from the database, not from memory").isNotSameAs(attempt);
        assertThat(found.getId().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(found.getDelivery().getId()).isEqualTo(delivery.getId());
        assertThat(found.getAttemptNumber()).isEqualTo(1);
        assertThat(found.getAttemptedAt()).as("by the database clock").isEqualTo(databaseNow());
        assertThat(found.getStatusCode()).isEqualTo(503);
        assertThat(found.getDurationMs()).isEqualTo(120);
        assertThat(found.getResponseHeaders()).containsExactlyElementsOf(responseHeaders);
        assertThat(found.getResponseSnippet()).isEqualTo("try again later ✓");
        assertThat(found.getError()).isNull();
    }

    /**
     * The time of an attempt is the database's, so the row is stored without one and the database
     * fills it in. The object that was saved learns it only when it is read again.
     */
    @Test
    void timeOfTheAttemptIsLeftToTheDatabase() {
        DeliveryAttempt attempt =
                attempts.saveAndFlush(
                        new DeliveryAttempt(delivery("orders"), 1, 200, 5, List.of(), "", null));

        assertThat(attempt.getAttemptedAt()).isNull();
        assertThat(reload(attempt.getId()).getAttemptedAt()).isEqualTo(databaseNow());
    }

    @Test
    void attemptWithoutAResponseHasOnlyAnError() {
        Delivery delivery = delivery("orders");

        UUID id =
                attempts.saveAndFlush(
                                new DeliveryAttempt(
                                        delivery, 1, null, 10_000, null, null, "Timed out"))
                        .getId();

        DeliveryAttempt found = reload(id);
        assertThat(found.getStatusCode()).isNull();
        assertThat(found.getDurationMs()).isEqualTo(10_000);
        assertThat(found.getResponseHeaders()).isNull();
        assertThat(found.getResponseSnippet()).isNull();
        assertThat(found.getError()).isEqualTo("Timed out");
        assertThat(
                        jdbc.sql(
                                        """
                                        SELECT response_headers IS NULL
                                        FROM delivery_attempts
                                        WHERE id = ?
                                        """)
                                .param(id)
                                .query(Boolean.class)
                                .single())
                .isTrue();
    }

    @Test
    void attemptThatWasNeverSentHasNoDuration() {
        UUID id =
                attempts.saveAndFlush(
                                new DeliveryAttempt(
                                        delivery("orders"),
                                        1,
                                        null,
                                        null,
                                        null,
                                        null,
                                        "Address is blocked"))
                        .getId();

        assertThat(reload(id).getDurationMs()).isNull();
    }

    @Test
    void findsTheAttemptsOfOneDeliveryInTheOrderOfTheirNumbers() {
        Delivery delivery = delivery("orders");
        Delivery other = delivery("invoices");
        UUID second = save(delivery, 2);
        UUID first = save(delivery, 1);
        UUID third = save(delivery, 3);
        save(other, 1);
        entityManager.clear();

        assertThat(attempts.findByDeliveryId(delivery.getId()))
                .extracting(DeliveryAttempt::getId)
                .containsExactly(first, second, third);
        assertThat(attempts.findByDeliveryId(UUID.randomUUID())).isEmpty();
    }

    /**
     * Two workers can make the same attempt when the claim of the first one ran out. Such attempts
     * come in the order of their ids, which is the order in which they were stored. Here the one
     * with the higher id is stored first, so that the order in the table is not the answer.
     */
    @Test
    void attemptsWithTheSameNumberAreFoundInTheOrderOfTheirIds() {
        Delivery delivery = delivery("orders");
        UUID higher = new UUID(0, 2);
        UUID lower = new UUID(0, 1);
        insert(higher, delivery, 1);
        insert(lower, delivery, 1);
        UUID next = save(delivery, 2);
        entityManager.clear();

        assertThat(attempts.findByDeliveryId(delivery.getId()))
                .extracting(DeliveryAttempt::getId)
                .containsExactly(lower, higher, next);
    }

    @Test
    void deliveryIsLoadedOnlyWhenItIsRead() {
        Delivery delivery = delivery("orders");
        UUID id = save(delivery, 1);

        DeliveryAttempt found = reload(id);

        assertThat(found.getDelivery().getId()).isEqualTo(delivery.getId());
        assertThat(Hibernate.isInitialized(found.getDelivery())).isFalse();
        assertThat(found.getDelivery().getState()).isEqualTo(DeliveryState.PENDING);
    }

    @Test
    void attemptOfAnUnknownDeliveryIsRefused() {
        Delivery unknown = deliveries.getReferenceById(UUID.randomUUID());
        DeliveryAttempt attempt = new DeliveryAttempt(unknown, 1, 200, 5, List.of(), "ok", null);

        assertThatThrownBy(() -> attempts.saveAndFlush(attempt))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Delivery delivery(String slug) {
        Source source = data.source(slug);
        return data.delivery(data.event(source), data.connection(source, data.destination()));
    }

    private UUID save(Delivery delivery, int attemptNumber) {
        return attempts.saveAndFlush(
                        new DeliveryAttempt(delivery, attemptNumber, 500, 20, List.of(), "", null))
                .getId();
    }

    private void insert(UUID id, Delivery delivery, int attemptNumber) {
        jdbc.sql("INSERT INTO delivery_attempts (id, delivery_id, attempt_number) VALUES (?, ?, ?)")
                .params(id, delivery.getId(), attemptNumber)
                .update();
    }

    /** Reads the attempt from the database again, and not from what the test already holds. */
    private DeliveryAttempt reload(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return attempts.findById(id).orElseThrow();
    }

    /** The database's now(), which stays the same for the whole test transaction. */
    private Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
