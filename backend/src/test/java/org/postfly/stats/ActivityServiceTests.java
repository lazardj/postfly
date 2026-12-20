package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.delivery.DeliveryAttemptRepository;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.sources.Source;
import org.postfly.stats.Activity.Attempts;
import org.postfly.stats.Activity.Part;
import org.postfly.stats.Activity.SourceEvents;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the activity counts, in which part of the period, against a real database. Each test asks at
 * one moment, by a clock of its own, and stores rows at the moments around it. These tests commit
 * their rows and clean up afterwards.
 */
@IntegrationTest
class ActivityServiceTests {

    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    /** The moment of the request: 12:30 on 1 March 2026, in UTC. */
    private static final Instant NOW = Instant.parse("2026-03-01T12:30:00Z");

    /** How a plan of the database names a read through an index, before the name of the index. */
    private static final String THROUGH_AN_INDEX =
            "(Index (Only )?Scan using|Bitmap Index Scan on) ";

    /** The part of the last 24 hours that has that moment in it. */
    private static final int LAST = 23;

    @Autowired private EventRepository events;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private PlatformTransactionManager transactions;

    private ActivityService activity;
    private Source orders;
    private Source invoices;
    private UUID delivery;
    private int attemptNumber;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        activity = new ActivityService(events, attempts, Clock.fixed(NOW, ZoneOffset.UTC));
        orders = data.source("orders");
        invoices = data.source("invoices");
        Event event = data.event(orders);
        delivery =
                data.delivery(
                                event,
                                data.connection(orders, data.destination("https://billing.test")))
                        .getId();
        // The event that the attempts are of, out of the way of the events that are counted.
        receivedAt(event.getId(), Instant.parse("2020-01-01T00:00:00Z"));
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // The answer

    @ParameterizedTest
    @EnumSource(Period.class)
    void partsAreThoseOfThePeriod(Period period) {
        List<Instant> bounds = period.bounds(NOW, BERLIN);

        Activity answer = activity.of(period, BERLIN);

        assertThat(answer.period()).isEqualTo(period.getName());
        assertThat(answer.timeZone()).isEqualTo("Europe/Berlin");
        assertThat(answer.parts()).hasSize(bounds.size() - 1);
        for (int i = 0; i < answer.parts().size(); i++) {
            assertThat(answer.parts().get(i).start()).isEqualTo(bounds.get(i));
            assertThat(answer.parts().get(i).end()).isEqualTo(bounds.get(i + 1));
        }
    }

    @Test
    void partWithoutAWebhookOrAnAttemptHasNoSourceAndNoAttempts() {
        Activity answer = activity.of(Period.DAY, UTC);

        assertThat(answer.parts())
                .hasSize(24)
                .allSatisfy(part -> {
                    assertThat(part.events()).isEmpty();
                    assertThat(part.attempts()).isEqualTo(new Attempts(0, 0, 0));
                });
    }

    // The webhooks

    @Test
    void webhooksAreCountedForEachSourceInThePartThatTheyArrivedIn() {
        received(orders, "2026-03-01T12:10:00Z");
        received(orders, "2026-03-01T12:29:59.999999Z");
        received(invoices, "2026-03-01T12:00:00Z");
        received(orders, "2026-03-01T11:59:59.999999Z");
        received(invoices, "2026-02-28T13:00:00Z");

        List<Part> parts = activity.of(Period.DAY, UTC).parts();

        assertThat(parts.get(LAST))
                .isEqualTo(
                        new Part(
                                Instant.parse("2026-03-01T12:00:00Z"),
                                Instant.parse("2026-03-01T13:00:00Z"),
                                List.of(
                                        new SourceEvents(orders.getId(), 2),
                                        new SourceEvents(invoices.getId(), 1)),
                                new Attempts(0, 0, 0)));
        assertThat(parts.get(LAST - 1).events())
                .containsExactly(new SourceEvents(orders.getId(), 1));
        assertThat(parts.getFirst().events())
                .containsExactly(new SourceEvents(invoices.getId(), 1));
        assertThat(parts.subList(1, LAST - 1))
                .allSatisfy(part -> assertThat(part.events()).isEmpty());
    }

    @Test
    void webhookBeforeThePeriodOrAtItsEndIsNotCounted() {
        received(orders, "2026-02-28T12:59:59.999999Z");
        received(orders, "2026-03-01T13:00:00Z");
        received(orders, "2026-03-02T09:00:00Z");

        assertThat(activity.of(Period.DAY, UTC).parts())
                .allSatisfy(part -> assertThat(part.events()).isEmpty());
    }

    @Test
    void sourceWithTheMostWebhooksComesFirst() {
        received(orders, "2026-03-01T12:01:00Z");
        received(invoices, "2026-03-01T12:02:00Z");
        received(invoices, "2026-03-01T12:03:00Z");

        assertThat(activity.of(Period.DAY, UTC).parts().get(LAST).events())
                .containsExactly(
                        new SourceEvents(invoices.getId(), 2), new SourceEvents(orders.getId(), 1));
    }

    @Test
    void ofTwoSourcesWithAsManyWebhooksTheOneWhoseIdComesFirstAsATextComesFirst() {
        received(orders, "2026-03-01T12:01:00Z");
        received(invoices, "2026-03-01T12:02:00Z");
        List<UUID> byText =
                List.of(orders.getId(), invoices.getId()).stream()
                        .sorted((a, b) -> a.toString().compareTo(b.toString()))
                        .toList();

        assertThat(activity.of(Period.DAY, UTC).parts().get(LAST).events())
                .extracting(SourceEvents::sourceId)
                .containsExactlyElementsOf(byText);
    }

    // The attempts

    @Test
    void attemptsAreCountedByWhatTheyCameTo() {
        for (Integer status : new Integer[] {200, 201, 204, 299}) {
            tried(status, "2026-03-01T12:05:00Z");
        }
        for (Integer status : new Integer[] {101, 301, 400, 404, 410, 429, 500, 503}) {
            tried(status, "2026-03-01T12:05:00Z");
        }
        tried(null, "2026-03-01T12:05:00Z");
        tried(null, "2026-03-01T12:06:00Z");

        assertThat(activity.of(Period.DAY, UTC).parts().get(LAST).attempts())
                .isEqualTo(new Attempts(4, 8, 2));
    }

    @Test
    void attemptsAreCountedInThePartThatTheyWereMadeIn() {
        tried(200, "2026-03-01T12:00:00Z");
        tried(500, "2026-03-01T11:59:59.999999Z");
        tried(null, "2026-02-28T13:00:00Z");
        tried(200, "2026-02-28T12:59:59.999999Z");
        tried(200, "2026-03-01T13:00:00Z");

        List<Part> parts = activity.of(Period.DAY, UTC).parts();

        assertThat(parts.get(LAST).attempts()).isEqualTo(new Attempts(1, 0, 0));
        assertThat(parts.get(LAST - 1).attempts()).isEqualTo(new Attempts(0, 1, 0));
        assertThat(parts.getFirst().attempts()).isEqualTo(new Attempts(0, 0, 1));
        assertThat(parts.subList(1, LAST - 1))
                .allSatisfy(part -> assertThat(part.attempts()).isEqualTo(new Attempts(0, 0, 0)));
    }

    // The period and the time zone

    @Test
    void partsOfAWeekAreSixHoursLong() {
        received(orders, "2026-03-01T06:00:00Z");
        received(orders, "2026-03-01T11:59:59Z");
        received(invoices, "2026-03-01T05:59:59Z");
        tried(200, "2026-02-22T18:00:00Z");

        List<Part> parts = activity.of(Period.WEEK, UTC).parts();

        assertThat(parts).hasSize(28);
        assertThat(parts.get(26).start()).isEqualTo("2026-03-01T06:00:00Z");
        assertThat(parts.get(26).events()).containsExactly(new SourceEvents(orders.getId(), 2));
        assertThat(parts.get(25).events()).containsExactly(new SourceEvents(invoices.getId(), 1));
        assertThat(parts.getFirst().attempts()).isEqualTo(new Attempts(1, 0, 0));
    }

    /** At 0:30 in Berlin it is still 23:30 the day before in UTC. */
    @Test
    void daysAreThoseOfTheTimeZone() {
        received(orders, "2026-02-28T23:30:00Z");
        received(invoices, "2026-02-28T22:30:00Z");

        List<Part> inBerlin = activity.of(Period.MONTH, BERLIN).parts();
        List<Part> inUtc = activity.of(Period.MONTH, UTC).parts();

        assertThat(inBerlin.getLast().start()).isEqualTo("2026-02-28T23:00:00Z");
        assertThat(inBerlin.getLast().events())
                .containsExactly(new SourceEvents(orders.getId(), 1));
        assertThat(inBerlin.get(28).events())
                .containsExactly(new SourceEvents(invoices.getId(), 1));
        assertThat(inUtc.get(28).start()).isEqualTo("2026-02-28T00:00:00Z");
        assertThat(inUtc.get(28).events()).hasSize(2);
        assertThat(inUtc.getLast().events()).isEmpty();
    }

    // What the questions cost

    /**
     * The questions find the rows of the period by their time, through an index, and do not read
     * every row. The tables of the tests are small enough that the database would read them whole
     * all the same, so the test forbids that and looks at what it does instead. A read of the whole
     * index would be no better: the index is asked for both ends of the period ({@code Index
     * Cond}).
     */
    @Test
    void webhooksAreFoundByTheirTimeThroughAnIndex() throws NoSuchMethodException {
        String plan =
                planOf(
                        EventRepository.class.getMethod(
                                "countBySourceInParts",
                                Instant[].class,
                                Instant.class,
                                Instant.class));

        assertFoundByTime(plan, "events_(source_)?time", "received_at");
    }

    @Test
    void attemptsAreFoundByTheirTimeThroughAnIndex() throws NoSuchMethodException {
        String plan =
                planOf(
                        DeliveryAttemptRepository.class.getMethod(
                                "countByResultInParts",
                                Instant[].class,
                                Instant.class,
                                Instant.class));

        assertFoundByTime(plan, "attempts_time", "attempted_at");
    }

    private static void assertFoundByTime(String plan, String index, String column) {
        assertThat(plan)
                .containsPattern(THROUGH_AN_INDEX + index)
                .containsPattern(
                        "Index Cond: \\(\\(%1$s >= [^)]*\\) AND \\(%1$s < ".formatted(column))
                .doesNotContain("Seq Scan");
    }

    /** What the database would do for the question of the method, for the last hour of NOW. */
    private String planOf(Method method) {
        String question =
                method.getAnnotation(Query.class)
                        .value()
                        .replace(":bounds", "'{2026-03-01T12:00:00Z,2026-03-01T13:00:00Z}'")
                        .replace(":since", "TIMESTAMPTZ '2026-03-01T12:00:00Z'")
                        .replace(":until", "TIMESTAMPTZ '2026-03-01T13:00:00Z'");
        return new TransactionTemplate(transactions)
                .execute(transaction -> {
                    jdbc.sql("SET LOCAL enable_seqscan = off").update();
                    return String.join(
                            "\n", jdbc.sql("EXPLAIN " + question).query(String.class).list());
                });
    }

    // Helpers

    /** Stores a webhook of the source that arrived at that moment. */
    private void received(Source source, String at) {
        receivedAt(data.event(source).getId(), Instant.parse(at));
    }

    private void receivedAt(UUID eventId, Instant at) {
        jdbc.sql("UPDATE events SET received_at = ? WHERE id = ?")
                .params(at.atOffset(ZoneOffset.UTC), eventId)
                .update();
    }

    /**
     * Stores an attempt that was made at that moment.
     *
     * @param status the status of the answer, or {@code null} for an attempt that got none
     */
    private void tried(Integer status, String at) {
        jdbc.sql(
                        """
                        INSERT INTO delivery_attempts
                          (delivery_id, attempt_number, attempted_at, status_code, error)
                        VALUES (?, ?, ?, ?, ?)
                        """)
                .params(
                        delivery,
                        ++attemptNumber,
                        Instant.parse(at).atOffset(ZoneOffset.UTC),
                        status,
                        status == null ? "Connection refused" : null)
                .update();
    }
}
