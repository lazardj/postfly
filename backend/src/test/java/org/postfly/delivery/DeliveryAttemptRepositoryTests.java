package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class DeliveryAttemptRepositoryTests {

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private TestData data;

    @Test
    void insertReturnsTheStoredAttempt() {
        Delivery delivery = delivery("orders");
        List<Header> responseHeaders =
                List.of(
                        new Header("Retry-After", "30"),
                        new Header("Set-Cookie", "a=1"),
                        new Header("Set-Cookie", "b=2"));

        DeliveryAttempt attempt =
                attempts.insert(
                        new NewDeliveryAttempt(
                                delivery.id(),
                                1,
                                503,
                                120,
                                responseHeaders,
                                "try again later ✓",
                                null));

        assertThat(attempt.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(attempt.deliveryId()).isEqualTo(delivery.id());
        assertThat(attempt.attemptNumber()).isEqualTo(1);
        assertThat(attempt.attemptedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(attempt.statusCode()).isEqualTo(503);
        assertThat(attempt.durationMs()).isEqualTo(120);
        assertThat(attempt.responseHeaders()).containsExactlyElementsOf(responseHeaders);
        assertThat(attempt.responseSnippet()).isEqualTo("try again later ✓");
        assertThat(attempt.error()).isNull();
        assertThat(attempts.findByDeliveryId(delivery.id())).containsExactly(attempt);
    }

    @Test
    void attemptWithoutAResponseHasOnlyAnError() {
        Delivery delivery = delivery("orders");

        DeliveryAttempt attempt =
                attempts.insert(
                        new NewDeliveryAttempt(
                                delivery.id(), 1, null, 10_000, null, null, "Timed out"));

        DeliveryAttempt found = attempts.findByDeliveryId(delivery.id()).getFirst();
        assertThat(found).isEqualTo(attempt);
        assertThat(found.statusCode()).isNull();
        assertThat(found.durationMs()).isEqualTo(10_000);
        assertThat(found.responseHeaders()).isNull();
        assertThat(found.responseSnippet()).isNull();
        assertThat(found.error()).isEqualTo("Timed out");
    }

    @Test
    void attemptThatWasNeverSentHasNoDuration() {
        Delivery delivery = delivery("orders");

        DeliveryAttempt attempt =
                attempts.insert(
                        new NewDeliveryAttempt(
                                delivery.id(), 1, null, null, null, null, "Address is blocked"));

        assertThat(attempt.durationMs()).isNull();
    }

    @Test
    void findByDeliveryIdReturnsThatDeliverysAttemptsInOrder() {
        Delivery delivery = delivery("orders");
        Delivery other = delivery("invoices");
        DeliveryAttempt second = insert(delivery, 2);
        DeliveryAttempt first = insert(delivery, 1);
        DeliveryAttempt third = insert(delivery, 3);
        insert(other, 1);

        assertThat(attempts.findByDeliveryId(delivery.id())).containsExactly(first, second, third);
        assertThat(attempts.findByDeliveryId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void insertRejectsAnUnknownDelivery() {
        NewDeliveryAttempt attempt =
                new NewDeliveryAttempt(UUID.randomUUID(), 1, 200, 5, List.of(), "ok", null);

        assertThatThrownBy(() -> attempts.insert(attempt))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Delivery delivery(String slug) {
        Source source = data.source(slug);
        return data.delivery(data.event(source), data.connection(source, data.destination()));
    }

    private DeliveryAttempt insert(Delivery delivery, int attemptNumber) {
        return attempts.insert(
                new NewDeliveryAttempt(delivery.id(), attemptNumber, 500, 20, List.of(), "", null));
    }
}
