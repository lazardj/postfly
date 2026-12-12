package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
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
class EventRepositoryTests {

    @Autowired private EventRepository events;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void insertReturnsTheStoredEvent() {
        Source source = data.source("orders");
        List<Header> headers =
                List.of(
                        new Header("Content-Type", "application/json"),
                        new Header("X-Signature", "sha256=abc"));
        byte[] body = "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8);

        Event event =
                events.insert(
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

        assertThat(event.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(event.sourceId()).isEqualTo(source.getId());
        assertThat(event.dedupeKey()).isEqualTo("evt_1");
        assertThat(event.method()).isEqualTo("PUT");
        assertThat(event.path()).isEqualTo("/in/orders");
        assertThat(event.query()).isEqualTo("a=1&b=two%20words");
        assertThat(event.headers()).isEqualTo(headers);
        assertThat(event.body()).isEqualTo(body);
        assertThat(event.contentType()).isEqualTo("application/json");
        assertThat(event.verified()).isTrue();
        assertThat(event.receivedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(events.findById(event.id()))
                .as("what was returned is what was stored")
                .contains(event);
    }

    @Test
    void optionalFieldsCanBeMissing() {
        Source source = data.source("orders");

        Event event =
                events.insert(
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

        Event found = events.findById(event.id()).orElseThrow();
        assertThat(found.dedupeKey()).isNull();
        assertThat(found.query()).isNull();
        assertThat(found.headers()).isEmpty();
        assertThat(found.body()).isEmpty();
        assertThat(found.contentType()).isNull();
        assertThat(found.verified()).isFalse();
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

        Event event = insertWithBody(body);

        assertThat(events.findById(event.id()).orElseThrow().body()).isEqualTo(body);
    }

    @Test
    void largeBodyIsStoredExactly() {
        byte[] body = new byte[1024 * 1024];
        new Random(42).nextBytes(body);

        Event event = insertWithBody(body);

        assertThat(events.findById(event.id()).orElseThrow().body()).isEqualTo(body);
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

        Event event =
                events.insert(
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

        assertThat(events.findById(event.id()).orElseThrow().headers())
                .containsExactlyElementsOf(headers);
        assertThat(
                        jdbc.sql("SELECT headers::text FROM events WHERE id = ?")
                                .param(event.id())
                                .query(String.class)
                                .single())
                .as("stored as an array of [name, value] pairs")
                .startsWith("[[\"X-B\", \"2\"], [\"x-a\", \"1\"], [\"X-B\", \"3\"]");
    }

    @Test
    void duplicateDedupeKeyIsNotStoredAgain() {
        Source source = data.source("orders");

        Event first = insertWithDedupeKey(source, "evt_1").orElseThrow();
        Optional<Event> second = insertWithDedupeKey(source, "evt_1");

        assertThat(second).isEmpty();
        assertThat(events.findIdByDedupeKey(source.getId(), "evt_1")).contains(first.id());
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void sameDedupeKeyOnAnotherSourceIsANewEvent() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");

        Event first = insertWithDedupeKey(orders, "evt_1").orElseThrow();
        Event second = insertWithDedupeKey(invoices, "evt_1").orElseThrow();

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(events.findIdByDedupeKey(orders.getId(), "evt_1")).contains(first.id());
        assertThat(events.findIdByDedupeKey(invoices.getId(), "evt_1")).contains(second.id());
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
    void insertRejectsAnUnknownSource() {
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

        assertThatThrownBy(() -> events.insert(event))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Event insertWithBody(byte[] body) {
        return events.insert(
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

    private Optional<Event> insertWithDedupeKey(Source source, String dedupeKey) {
        return events.insert(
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
