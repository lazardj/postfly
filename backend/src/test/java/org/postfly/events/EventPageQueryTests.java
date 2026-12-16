package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * The queries behind the list of events and behind one event: which ids a page has and in which
 * order, and what is read of an event without reading all of it.
 */
@IntegrationTest
@Transactional
class EventPageQueryTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");

    @Autowired private EventRepository events;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    private Source source;

    @BeforeEach
    void createTheSource() {
        source = data.source("orders");
    }

    // The order of a page

    @Test
    void idsComeByTheTimeTheEventsWereReceivedTheNewestFirst() {
        UUID second = eventAt(NOON.plusSeconds(2));
        UUID first = eventAt(NOON.plusSeconds(1));
        UUID third = eventAt(NOON.plusSeconds(3));

        assertThat(all()).containsExactly(third, second, first);
    }

    @Test
    void eventsOfTheSameMomentComeByTheirIdsTheLargestFirst() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(eventAt(NOON));
        }
        UUID later = eventAt(NOON.plus(1, ChronoUnit.MICROS));
        UUID earlier = eventAt(NOON.minus(1, ChronoUnit.MICROS));

        List<UUID> expected = new ArrayList<>();
        expected.add(later);
        expected.addAll(ids.stream().sorted(Comparator.<UUID>naturalOrder().reversed()).toList());
        expected.add(earlier);
        assertThat(all()).containsExactlyElementsOf(expected);
        assertThat(ids.stream().sorted().toList())
                .as("a UUID is ordered in Java as in PostgreSQL, for ids of one kind")
                .isEqualTo(
                        jdbc.sql("SELECT id FROM events WHERE received_at = ? ORDER BY id")
                                .param(NOON.atOffset(ZoneOffset.UTC))
                                .query(UUID.class)
                                .list());
    }

    @Test
    void pageHasNoMoreIdsThanItsLimit() {
        UUID first = eventAt(NOON.plusSeconds(1));
        UUID second = eventAt(NOON.plusSeconds(2));
        UUID third = eventAt(NOON.plusSeconds(3));

        assertThat(page(null, null, null, null, null, null, 1)).containsExactly(third);
        assertThat(page(null, null, null, null, null, null, 2)).containsExactly(third, second);
        assertThat(page(null, null, null, null, null, null, 3))
                .containsExactly(third, second, first);
        assertThat(page(null, null, null, null, null, null, 4))
                .containsExactly(third, second, first);
    }

    @Test
    void thereAreNoIdsWhileThereIsNoEvent() {
        assertThat(all()).isEmpty();
    }

    // Going on after a page

    @Test
    void pageAfterAnEventHasTheEventsThatComeBehindIt() {
        UUID oldest = eventAt(NOON.minusSeconds(1));
        UUID sameTimeSmallerId = eventAt(NOON);
        UUID last = eventAt(NOON);
        UUID sameTimeLargerId = eventAt(NOON);
        UUID newest = eventAt(NOON.plusSeconds(1));

        assertThat(all())
                .containsExactly(newest, sameTimeLargerId, last, sameTimeSmallerId, oldest);
        assertThat(page(null, null, null, null, null, new EventCursor(NOON, last), 100))
                .as("neither the event itself nor one before it")
                .containsExactly(sameTimeSmallerId, oldest);
        assertThat(page(null, null, null, null, null, new EventCursor(NOON, last), 1))
                .containsExactly(sameTimeSmallerId);
        assertThat(
                        page(
                                null,
                                null,
                                null,
                                null,
                                null,
                                new EventCursor(NOON.minusSeconds(1), oldest),
                                100))
                .as("after the last one")
                .isEmpty();
    }

    @Test
    void pageGoesOnAfterAnEventThatIsNoLongerThere() {
        UUID oldest = eventAt(NOON.minusSeconds(1));
        UUID sameTimeSmallerId = eventAt(NOON);
        UUID deleted = eventAt(NOON);
        UUID newest = eventAt(NOON.plusSeconds(1));
        jdbc.sql("DELETE FROM events WHERE id = ?").param(deleted).update();

        assertThat(page(null, null, null, null, null, new EventCursor(NOON, deleted), 100))
                .containsExactly(sameTimeSmallerId, oldest)
                .doesNotContain(newest);
    }

    /** The time of a cursor is the time as the database has it, to the microsecond. */
    @Test
    void placeToGoOnFromIsExactToTheMicrosecond() {
        Instant time = Instant.parse("2026-03-01T12:00:00.123456Z");
        UUID before = eventAt(time.minus(1, ChronoUnit.MICROS));
        UUID at = eventAt(time);
        UUID after = eventAt(time.plus(1, ChronoUnit.MICROS));

        EventPlace read =
                events.findPage(null, time, null, null, null, null, null, null, 100).getLast();

        assertThat(read.getId()).isEqualTo(at);
        assertThat(read.getReceivedAt()).isEqualTo(time);
        assertThat(events.findSummaries(List.of(at)).getFirst().receivedAt()).isEqualTo(time);
        assertThat(
                        page(
                                null,
                                null,
                                null,
                                null,
                                null,
                                new EventCursor(read.getReceivedAt(), read.getId()),
                                100))
                .containsExactly(before)
                .doesNotContain(after);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 7, 20})
    void pagesOneAfterTheOtherHaveEveryEventOnce(int limit) {
        Random random = new Random(7);
        List<UUID> stored = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            // A few moments only, so that several events share each of them.
            stored.add(eventAt(NOON.plusSeconds(random.nextInt(4))));
        }
        List<UUID> expected = all();

        List<UUID> paged = new ArrayList<>();
        EventCursor after = null;
        // A place that leads nowhere must fail this test and not keep it going for ever.
        for (int pages = 0; ; pages++) {
            assertThat(pages).as("pages that had events").isLessThanOrEqualTo(stored.size());
            List<EventPlace> places =
                    events.findPage(
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            after == null ? null : after.receivedAt(),
                            after == null ? null : after.id(),
                            limit);
            if (places.isEmpty()) {
                break;
            }
            assertThat(places).hasSizeLessThanOrEqualTo(limit);
            paged.addAll(places.stream().map(EventPlace::getId).toList());
            after = new EventCursor(places.getLast().getReceivedAt(), places.getLast().getId());
        }

        assertThat(expected).containsExactlyInAnyOrderElementsOf(stored);
        assertThat(paged).containsExactlyElementsOf(expected);
    }

    // What limits a page

    @Test
    void sourceLimitsThePageToItsEvents() {
        Source invoices = data.source("invoices");
        Source quiet = data.source("quiet");
        UUID order = eventAt(NOON);
        UUID invoice = event(invoices, null, List.of(), NOON.plusSeconds(1));
        UUID laterOrder = eventAt(NOON.plusSeconds(2));

        assertThat(page(source.getId(), null, null, null, null, null, 100))
                .containsExactly(laterOrder, order);
        assertThat(page(invoices.getId(), null, null, null, null, null, 100))
                .containsExactly(invoice);
        assertThat(page(quiet.getId(), null, null, null, null, null, 100)).isEmpty();
        assertThat(page(UUID.randomUUID(), null, null, null, null, null, 100)).isEmpty();
    }

    @Test
    void timesLimitThePageFromTheFirstOnAndToBeforeTheSecond() {
        UUID justBefore = eventAt(NOON.minus(1, ChronoUnit.MICROS));
        UUID atNoon = eventAt(NOON);
        UUID justAfter = eventAt(NOON.plus(1, ChronoUnit.MICROS));
        UUID anHourLater = eventAt(NOON.plus(1, ChronoUnit.HOURS));

        assertThat(page(null, NOON, null, null, null, null, 100))
                .as("from a moment on, with the moment")
                .containsExactly(anHourLater, justAfter, atNoon);
        assertThat(page(null, null, NOON, null, null, null, 100))
                .as("to a moment, without the moment")
                .containsExactly(justBefore);
        assertThat(page(null, NOON, NOON.plus(1, ChronoUnit.HOURS), null, null, null, 100))
                .containsExactly(justAfter, atNoon);
        assertThat(page(null, NOON, NOON, null, null, null, 100))
                .as("from a moment to the same moment is no time at all")
                .isEmpty();
        assertThat(page(null, NOON.plus(1, ChronoUnit.HOURS), NOON, null, null, null, 100))
                .as("the wrong way round")
                .isEmpty();
        assertThat(page(null, NOON.plus(2, ChronoUnit.HOURS), null, null, null, null, 100))
                .isEmpty();
    }

    @Test
    void stateLimitsThePageToTheEventsWithADeliveryInIt() {
        Connection connection = data.connection(source, data.destination());
        UUID noDelivery = eventAt(NOON);
        UUID pending = eventAt(NOON.plusSeconds(1));
        delivery(pending, connection, "PENDING");
        UUID failedAndSucceeded = eventAt(NOON.plusSeconds(2));
        delivery(failedAndSucceeded, connection, "FAILED");
        delivery(failedAndSucceeded, connection, "SUCCEEDED");
        UUID failedTwice = eventAt(NOON.plusSeconds(3));
        delivery(failedTwice, connection, "FAILED");
        delivery(failedTwice, connection, "FAILED");

        assertThat(page(null, null, null, "FAILED", null, null, 100))
                .as("an event with two such deliveries is there once")
                .containsExactly(failedTwice, failedAndSucceeded);
        assertThat(page(null, null, null, "SUCCEEDED", null, null, 100))
                .containsExactly(failedAndSucceeded);
        assertThat(page(null, null, null, "PENDING", null, null, 100)).containsExactly(pending);
        assertThat(page(null, null, null, "FILTERED", null, null, 100)).isEmpty();
        assertThat(page(null, null, null, "failed", null, null, 100))
                .as("a state is named as it is stored")
                .isEmpty();
        assertThat(all()).contains(noDelivery).hasSize(4);
    }

    @Test
    void searchFindsTheEventsWithThatDedupeKeyOrWithAHeaderOfThatValue() {
        UUID byKey = event(source, "evt_123", List.of(), NOON);
        UUID byHeader =
                event(
                        source,
                        null,
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("X-Request-Id", "evt_123")),
                        NOON.plusSeconds(1));
        UUID byRepeatedHeader =
                event(
                        source,
                        null,
                        List.of(new Header("X-Tag", "a"), new Header("X-Tag", "evt_123")),
                        NOON.plusSeconds(2));
        event(
                source,
                "evt_1234",
                List.of(new Header("X-Request-Id", "evt_12"), new Header("evt_123", "name")),
                NOON.plusSeconds(3));

        assertThat(search("evt_123")).containsExactly(byRepeatedHeader, byHeader, byKey);
        assertThat(search("application/json")).containsExactly(byHeader);
        assertThat(search("a")).containsExactly(byRepeatedHeader);
    }

    @Test
    void searchIsForTheWholeValueInItsCaseAndNotForOtherPartsOfAnEvent() {
        Source invoices = data.source("invoices");
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        invoices.getId(),
                                        "Evt_9",
                                        "PATCH",
                                        "/in/invoices",
                                        "token=in-the-query",
                                        List.of(new Header("X-Shop", "Value Of The Header")),
                                        "in-the-body".getBytes(StandardCharsets.UTF_8),
                                        "text/plain",
                                        true))
                        .orElseThrow();

        assertThat(search("Evt_9")).containsExactly(id);
        assertThat(search("Value Of The Header")).containsExactly(id);
        for (String other :
                List.of(
                        "evt_9",
                        "Evt_",
                        "Evt_9 ",
                        "value of the header",
                        "Value Of",
                        "X-Shop",
                        "PATCH",
                        "/in/invoices",
                        "invoices",
                        "token=in-the-query",
                        "in-the-query",
                        "in-the-body",
                        "text/plain",
                        "%",
                        "Evt__",
                        invoices.getId().toString())) {
            assertThat(search(other)).as(other).isEmpty();
        }
    }

    @Test
    void searchForAnIdFindsTheEventWithIt() {
        UUID wanted = eventAt(NOON);
        UUID keyIsThatId = event(source, wanted.toString(), List.of(), NOON.plusSeconds(1));
        eventAt(NOON.plusSeconds(2));

        assertThat(
                        events.findPage(
                                null, null, null, null, wanted.toString(), wanted, null, null, 100))
                .extracting(EventPlace::getId)
                .containsExactly(keyIsThatId, wanted);
        assertThat(search(wanted.toString()))
                .as("as text alone, an id is searched for like any other text")
                .containsExactly(keyIsThatId);
        assertThat(events.findPage(null, null, null, null, null, wanted, null, null, 100))
                .as("without a search, an id to search for limits nothing")
                .hasSize(3);
    }

    @Test
    void limitsOfEveryKindApplyTogether() {
        Source invoices = data.source("invoices");
        Connection connection = data.connection(source, data.destination());
        List<Header> wanted = List.of(new Header("X-Topic", "paid"));
        UUID first = event(source, null, wanted, NOON);
        delivery(first, connection, "FAILED");
        UUID second = event(source, null, wanted, NOON.plusSeconds(1));
        delivery(second, connection, "FAILED");
        UUID third = event(source, null, wanted, NOON.plusSeconds(2));
        delivery(third, connection, "FAILED");
        // Each of these is left out by one of the limits.
        delivery(event(source, null, wanted, NOON.minusSeconds(1)), connection, "FAILED");
        delivery(event(source, null, wanted, NOON.plusSeconds(3)), connection, "FAILED");
        delivery(event(source, null, wanted, NOON.plusSeconds(1)), connection, "SUCCEEDED");
        delivery(
                event(source, null, List.of(new Header("X-Topic", "sent")), NOON.plusSeconds(1)),
                connection,
                "FAILED");
        event(invoices, null, wanted, NOON.plusSeconds(1));

        assertThat(page(source.getId(), NOON, NOON.plusSeconds(3), "FAILED", "paid", null, 100))
                .containsExactly(third, second, first);
        assertThat(
                        page(
                                source.getId(),
                                NOON,
                                NOON.plusSeconds(3),
                                "FAILED",
                                "paid",
                                new EventCursor(NOON.plusSeconds(2), third),
                                1))
                .containsExactly(second);
    }

    // What is read of an event

    @Test
    void summaryHasEveryFieldOfAnEventButItsHeadersAndItsBody() {
        byte[] body =
                "{\"type\": \"order.paid\", \"sign\": \"€\"}".getBytes(StandardCharsets.UTF_8);
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        "evt_1",
                                        "PUT",
                                        "/in/orders",
                                        "a=1&b=two%20words",
                                        List.of(new Header("X-Signature", "sha256=abc")),
                                        body,
                                        "application/json",
                                        true))
                        .orElseThrow();
        Instant receivedAt =
                jdbc.sql("SELECT received_at FROM events WHERE id = ?")
                        .param(id)
                        .query(java.time.OffsetDateTime.class)
                        .single()
                        .toInstant();

        List<EventSummary> found = events.findSummaries(List.of(id));

        assertThat(found)
                .containsExactly(
                        new EventSummary(
                                id,
                                source.getId(),
                                "evt_1",
                                "PUT",
                                "/in/orders",
                                "a=1&b=two%20words",
                                "application/json",
                                body.length,
                                true,
                                receivedAt));
        assertThat(body.length).as("bytes, not characters: the sign has three").isEqualTo(37);
    }

    @Test
    void summaryOfAnEventWithoutWhatAnEventCanBeWithout() {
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

        EventSummary summary = events.findSummaries(List.of(id)).getFirst();

        assertThat(summary.dedupeKey()).isNull();
        assertThat(summary.query()).isNull();
        assertThat(summary.contentType()).isNull();
        assertThat(summary.bodySize()).isZero();
        assertThat(summary.verified()).isFalse();
    }

    @Test
    void sizeOfALargeBodyIsItsNumberOfBytes() {
        byte[] body = new byte[1024 * 1024];
        new Random(1).nextBytes(body);
        UUID id = eventWithBody(body, "application/octet-stream");

        assertThat(events.findSummaries(List.of(id)).getFirst().bodySize()).isEqualTo(1024 * 1024);
    }

    @Test
    void summariesAreOfTheEventsThatAreThere() {
        UUID first = eventAt(NOON);
        UUID second = eventAt(NOON.plusSeconds(1));
        eventAt(NOON.plusSeconds(2));

        assertThat(events.findSummaries(List.of(second, UUID.randomUUID(), first)))
                .extracting(EventSummary::id)
                .containsExactlyInAnyOrder(first, second);
        assertThat(events.findSummaries(List.of(UUID.randomUUID()))).isEmpty();
        assertThat(events.findSummaries(List.of())).isEmpty();
    }

    @Test
    void summaryDoesNotShowTheQueryInALog() {
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        "evt_1",
                                        "POST",
                                        "/in/orders",
                                        "token=abc",
                                        List.of(),
                                        new byte[16],
                                        "application/json",
                                        true))
                        .orElseThrow();

        assertThat(events.findSummaries(List.of(id)).getFirst().toString())
                .contains(id.toString(), source.getId().toString(), "POST", "/in/orders")
                .contains("bodyBytes=16")
                .doesNotContain("token=abc");
    }

    @Test
    void headersAreReadInTheirOrderAndCaseWithTheirRepeats() {
        List<Header> headers =
                List.of(
                        new Header("X-Tag", "b"),
                        new Header("content-type", "application/json"),
                        new Header("X-TAG", "a"),
                        new Header("X-Empty", ""),
                        new Header("X-Tag", "b"));
        UUID id = event(source, null, headers, NOON);
        entityManager.clear();

        assertThat(events.findHeaders(id).orElseThrow().headers()).isEqualTo(headers);
        assertThat(events.findHeaders(event(source, null, List.of(), NOON)).orElseThrow().headers())
                .isEmpty();
        assertThat(events.findHeaders(UUID.randomUUID())).isEmpty();
    }

    @Test
    void bodyIsReadByteForByteWithWhatTheRequestSaidItIs() {
        byte[] bytes = new byte[256];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        UUID id = eventWithBody(bytes, "application/x-something; charset=binary");
        entityManager.clear();

        EventBody body = events.findBody(id).orElseThrow();

        assertThat(body.bytes()).isEqualTo(bytes);
        assertThat(body.contentType()).isEqualTo("application/x-something; charset=binary");
    }

    @Test
    void bodyCanBeEmptyAndOfNoStatedKind() {
        UUID id = eventWithBody(new byte[0], null);

        EventBody body = events.findBody(id).orElseThrow();

        assertThat(body.bytes()).isEmpty();
        assertThat(body.contentType()).isNull();
        assertThat(events.findBody(UUID.randomUUID())).isEmpty();
    }

    // Helpers

    private List<UUID> all() {
        return page(null, null, null, null, null, null, 1000);
    }

    private List<UUID> search(String text) {
        return page(null, null, null, null, text, null, 1000);
    }

    private List<UUID> page(
            UUID sourceId,
            Instant since,
            Instant until,
            String state,
            String search,
            EventCursor after,
            int limit) {
        return events
                .findPage(
                        sourceId,
                        since,
                        until,
                        state,
                        search,
                        null,
                        after == null ? null : after.receivedAt(),
                        after == null ? null : after.id(),
                        limit)
                .stream()
                .map(EventPlace::getId)
                .toList();
    }

    private UUID eventAt(Instant receivedAt) {
        return event(source, null, List.of(), receivedAt);
    }

    private UUID event(Source of, String dedupeKey, List<Header> headers, Instant receivedAt) {
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        of.getId(),
                                        dedupeKey,
                                        "POST",
                                        "/in/" + of.getSlug(),
                                        null,
                                        headers,
                                        "{}".getBytes(StandardCharsets.UTF_8),
                                        "application/json",
                                        true))
                        .orElseThrow();
        jdbc.sql("UPDATE events SET received_at = ? WHERE id = ?")
                .params(receivedAt.atOffset(ZoneOffset.UTC), id)
                .update();
        return id;
    }

    private UUID eventWithBody(byte[] body, String contentType) {
        return events.insertUnlessDuplicate(
                        new NewEvent(
                                source.getId(),
                                null,
                                "POST",
                                "/in/orders",
                                null,
                                List.of(),
                                body,
                                contentType,
                                true))
                .orElseThrow();
    }

    private void delivery(UUID eventId, Connection connection, String state) {
        jdbc.sql(
                        """
                        INSERT INTO deliveries (event_id, connection_id, destination_id, state)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(eventId, connection.getId(), connection.getDestination().getId(), state)
                .update();
    }
}
