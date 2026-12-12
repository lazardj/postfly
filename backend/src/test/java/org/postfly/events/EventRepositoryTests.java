package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class EventRepositoryTests {

    @Autowired private EventRepository events;

    @Autowired private SourceRepository sources;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void storedEventIsReadBackWithEveryField() {
        Source source = data.source("orders");
        List<Header> headers =
                List.of(
                        new Header("Content-Type", "application/json"),
                        new Header("X-Signature", "sha256=abc"));
        byte[] body = "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8);

        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        "evt_1",
                                        "PUT",
                                        "/in/orders",
                                        "a=1&b=two%20words",
                                        headers,
                                        body,
                                        "application/json",
                                        true))
                        .orElseThrow();

        Event event = events.findById(id).orElseThrow();
        assertThat(event.getId()).isEqualTo(id);
        assertThat(id.version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(event.getSource().getId()).isEqualTo(source.getId());
        assertThat(event.getDedupeKey()).isEqualTo("evt_1");
        assertThat(event.getMethod()).isEqualTo("PUT");
        assertThat(event.getPath()).isEqualTo("/in/orders");
        assertThat(event.getQuery()).isEqualTo("a=1&b=two%20words");
        assertThat(event.getHeaders()).isEqualTo(headers);
        assertThat(event.getBody()).isEqualTo(body);
        assertThat(event.getContentType()).isEqualTo("application/json");
        assertThat(event.isVerified()).isTrue();
        assertThat(event.getReceivedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void optionalFieldsCanBeMissing() {
        Source source = data.source("orders");

        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        null,
                                        "POST",
                                        "/in/orders",
                                        null,
                                        List.of(),
                                        new byte[0],
                                        null,
                                        false))
                        .orElseThrow();

        Event found = events.findById(id).orElseThrow();
        assertThat(found.getDedupeKey()).isNull();
        assertThat(found.getQuery()).isNull();
        assertThat(found.getHeaders()).isEmpty();
        assertThat(found.getBody()).isEmpty();
        assertThat(found.getContentType()).isNull();
        assertThat(found.isVerified()).isFalse();
    }

    @Test
    void bodyBytesAreStoredExactly() {
        // Not valid UTF-8, with zero bytes, a byte order mark and a trailing newline.
        byte[] body = {
            (byte) 0xef,
            (byte) 0xbb,
            (byte) 0xbf,
            '{',
            '}',
            0,
            (byte) 0xff,
            (byte) 0xfe,
            0,
            '\r',
            '\n'
        };

        UUID id = insertWithBody(body);

        assertThat(events.findById(id).orElseThrow().getBody()).isEqualTo(body);
    }

    @Test
    void largeBodyIsStoredExactly() {
        byte[] body = new byte[1024 * 1024];
        new Random(42).nextBytes(body);

        UUID id = insertWithBody(body);

        assertThat(events.findById(id).orElseThrow().getBody()).isEqualTo(body);
    }

    /**
     * Whoever holds an event holds the stored body itself, not a copy. Should a byte of it ever be
     * changed by mistake, the stored body must stay as it was received.
     */
    @Test
    void bodyThatWasChangedInMemoryIsNeverWrittenBack() {
        byte[] body = "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8);
        UUID id = insertWithBody(body);

        Event event = events.findById(id).orElseThrow();
        event.getBody()[0] = '!';
        entityManager.flush();

        assertThat(
                        jdbc.sql("SELECT body FROM events WHERE id = ?")
                                .param(id)
                                .query(byte[].class)
                                .single())
                .isEqualTo(body);
    }

    @Test
    void headersKeepTheirOrderCaseAndRepeats() {
        List<Header> headers =
                List.of(
                        new Header("X-B", "2"),
                        new Header("x-a", "1"),
                        new Header("X-B", "3"),
                        new Header("X-Empty", ""),
                        new Header("X-Quotes", "say \"hi\" \\ back"),
                        new Header("X-Latin", "café ü"));

        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        data.source("orders").getId(),
                                        null,
                                        "POST",
                                        "/in/orders",
                                        null,
                                        headers,
                                        new byte[0],
                                        null,
                                        true))
                        .orElseThrow();

        assertThat(events.findById(id).orElseThrow().getHeaders())
                .containsExactlyElementsOf(headers);
        assertThat(
                        jdbc.sql("SELECT headers::text FROM events WHERE id = ?")
                                .param(id)
                                .query(String.class)
                                .single())
                .as("stored as an array of [name, value] pairs")
                .startsWith("[[\"X-B\", \"2\"], [\"x-a\", \"1\"], [\"X-B\", \"3\"]");
    }

    @Test
    void headersThatWereReadCannotBeChanged() {
        UUID id = insertWithDedupeKey(data.source("orders"), null).orElseThrow();

        List<Header> headers = events.findById(id).orElseThrow().getHeaders();

        assertThatThrownBy(() -> headers.add(new Header("X-Added", "later")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void duplicateDedupeKeyIsNotStoredAgain() {
        Source source = data.source("orders");

        UUID first = insertWithDedupeKey(source, "evt_1").orElseThrow();
        Optional<UUID> second = insertWithDedupeKey(source, "evt_1");

        assertThat(second).isEmpty();
        assertThat(events.findIdByDedupeKey(source.getId(), "evt_1")).contains(first);
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void sameDedupeKeyOnAnotherSourceIsANewEvent() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");

        UUID first = insertWithDedupeKey(orders, "evt_1").orElseThrow();
        UUID second = insertWithDedupeKey(invoices, "evt_1").orElseThrow();

        assertThat(second).isNotEqualTo(first);
        assertThat(events.findIdByDedupeKey(orders.getId(), "evt_1")).contains(first);
        assertThat(events.findIdByDedupeKey(invoices.getId(), "evt_1")).contains(second);
    }

    @Test
    void eventsWithoutADedupeKeyAreAlwaysStored() {
        Source source = data.source("orders");

        assertThat(insertWithDedupeKey(source, null)).isPresent();
        assertThat(insertWithDedupeKey(source, null)).isPresent();
        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void findsNothingForAnUnknownIdOrDedupeKey() {
        Source source = data.source("orders");
        insertWithDedupeKey(source, "evt_1");

        assertThat(events.findById(UUID.randomUUID())).isEmpty();
        assertThat(events.findIdByDedupeKey(source.getId(), "evt_2")).isEmpty();
        assertThat(events.findIdByDedupeKey(UUID.randomUUID(), "evt_1")).isEmpty();
    }

    @Test
    void eventForAnUnknownSourceIsRefused() {
        NewEvent event =
                new NewEvent(
                        UUID.randomUUID(),
                        null,
                        "POST",
                        "/in/gone",
                        null,
                        List.of(),
                        new byte[0],
                        null,
                        true);

        assertThatThrownBy(() -> events.insertUnlessDuplicate(event))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sourceIsLoadedOnlyWhenItIsRead() {
        Source source = data.source("orders");
        UUID id = insertWithDedupeKey(source, null).orElseThrow();
        entityManager.clear();

        Event event = events.findById(id).orElseThrow();

        assertThat(event.getSource().getId()).isEqualTo(source.getId());
        assertThat(Hibernate.isInitialized(event.getSource())).isFalse();
        assertThat(event.getSource().getSlug()).isEqualTo("orders");
    }

    @Test
    void toStringLeavesOutHeadersQueryAndBody() {
        Source source = data.source("orders");
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        "evt_1",
                                        "POST",
                                        "/in/orders",
                                        "token=abc",
                                        List.of(new Header("Authorization", "Bearer tok_s3cret")),
                                        "{\"card\": \"4242\"}".getBytes(StandardCharsets.UTF_8),
                                        "application/json",
                                        true))
                        .orElseThrow();

        assertThat(events.findById(id).orElseThrow().toString())
                .contains(id.toString(), source.getId().toString(), "POST", "/in/orders")
                .contains("bodyBytes=16")
                .doesNotContain("4242", "tok_s3cret", "Authorization", "token=abc");
    }

    @Test
    void deletingTheSourceDeletesItsEvents() {
        Source source = data.source("orders");
        insertWithDedupeKey(source, "evt_1");
        insertWithDedupeKey(source, null);

        sources.deleteById(source.getId());
        sources.flush();

        assertThat(countEvents(source)).isZero();
    }

    private UUID insertWithBody(byte[] body) {
        return events.insertUnlessDuplicate(
                        new NewEvent(
                                data.source("orders").getId(),
                                null,
                                "POST",
                                "/in/orders",
                                null,
                                List.of(),
                                body,
                                "application/octet-stream",
                                true))
                .orElseThrow();
    }

    private Optional<UUID> insertWithDedupeKey(Source source, String dedupeKey) {
        return events.insertUnlessDuplicate(
                new NewEvent(
                        source.getId(),
                        dedupeKey,
                        "POST",
                        "/in/" + source.getSlug(),
                        null,
                        List.of(),
                        new byte[0],
                        null,
                        true));
    }

    private long countEvents(Source source) {
        return jdbc.sql("SELECT count(*) FROM events WHERE source_id = ?")
                .param(source.getId())
                .query(Long.class)
                .single();
    }
}
