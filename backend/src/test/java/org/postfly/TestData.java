package org.postfly;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.crypto.EncryptedValue;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryOrigin;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.delivery.NewDelivery;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.events.NewEvent;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Creates the rows a test needs but does not care about. Available in every integration test. */
@TestComponent
public class TestData {

    private final SourceRepository sources;
    private final DestinationRepository destinations;
    private final ConnectionRepository connections;
    private final EventRepository events;
    private final DeliveryRepository deliveries;
    private final JsonMapper json;
    private final JdbcClient jdbc;
    private final EntityManager entityManager;

    TestData(
            SourceRepository sources,
            DestinationRepository destinations,
            ConnectionRepository connections,
            EventRepository events,
            DeliveryRepository deliveries,
            JsonMapper json,
            JdbcClient jdbc,
            EntityManager entityManager) {
        this.entityManager = entityManager;
        this.jdbc = jdbc;
        this.sources = sources;
        this.destinations = destinations;
        this.connections = connections;
        this.events = events;
        this.deliveries = deliveries;
        this.json = json;
    }

    /** An enabled source with no verification and no deduplication. */
    public Source source(String slug) {
        return source(
                slug, "Source " + slug, "none", json("{}"), null, DedupeMode.NONE, null, true);
    }

    /** A source with every setting as given. */
    public Source source(
            String slug,
            String name,
            String verifier,
            JsonNode verifierConfig,
            EncryptedValue secret,
            DedupeMode dedupeMode,
            String dedupeHeader,
            boolean enabled) {
        Source source = new Source(slug, name, verifier);
        source.setVerifierConfig(verifierConfig);
        source.setSecret(secret);
        source.setDedupeMode(dedupeMode);
        source.setDedupeHeader(dedupeHeader);
        source.setEnabled(enabled);
        // Written at once, so that rows which a test stores with SQL can refer to the source.
        return sources.saveAndFlush(source);
    }

    /** A destination with no headers and no signing secret. */
    public Destination destination() {
        return destination("https://billing.test/hooks");
    }

    /** A destination with the URL, no headers and no signing secret. */
    public Destination destination(String url) {
        // Written at once, so that rows which a test stores with SQL can refer to it.
        return destinations.saveAndFlush(new Destination("Billing", url));
    }

    /** An enabled connection that matches every event. */
    public Connection connection(Source source, Destination destination) {
        return connection(source, destination, null, true);
    }

    /**
     * A connection with the filter rules as given. They are stored as they are, without the check
     * that saving a connection normally does.
     */
    public Connection connection(
            Source source, Destination destination, JsonNode filterRules, boolean enabled) {
        Connection connection = new Connection(source, destination);
        connection.setFilterRules(filterRules);
        connection.setRetryPolicy(json("{\"maxAttempts\": 8}"));
        connection.setEnabled(enabled);
        // Written at once, so that rows which a test stores with SQL can refer to it.
        return connections.saveAndFlush(connection);
    }

    /** A verified JSON event with no dedupe key. */
    public Event event(Source source) {
        return event(
                source,
                "POST",
                List.of(new Header("Content-Type", "application/json")),
                "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A verified event with no dedupe key, and with the method, headers and body as given. The
     * request that brought it had the query {@code from=source}.
     */
    public Event event(Source source, String method, List<Header> headers, byte[] body) {
        String contentType =
                headers.stream()
                        .filter(header -> header.name().equalsIgnoreCase("Content-Type"))
                        .map(Header::value)
                        .findFirst()
                        .orElse(null);
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        null,
                                        method,
                                        "/in/" + source.getSlug(),
                                        "from=source",
                                        headers,
                                        body,
                                        contentType,
                                        true))
                        .orElseThrow();
        return events.findById(id).orElseThrow();
    }

    /** A pending delivery of the event through the connection. */
    public Delivery delivery(Event event, Connection connection) {
        UUID id =
                deliveries.insert(
                        new NewDelivery(
                                event.getId(),
                                connection.getId(),
                                connection.getDestination().getId(),
                                DeliveryState.PENDING,
                                DeliveryOrigin.INGEST,
                                null));
        return deliveries.findById(id).orElseThrow();
    }

    /**
     * Claims the delivery for its next attempt, as a worker does. The delivery must be due.
     *
     * <p>This makes Hibernate forget what the test has read so far, because a claim returns a
     * delivery that Hibernate already knows as it was read then. See {@link
     * DeliveryRepository#claimDue}.
     */
    public Delivery claim(UUID deliveryId) {
        entityManager.clear();
        return deliveries.claimDue(1000, Duration.ofSeconds(30), Map.of()).stream()
                .filter(claimed -> claimed.getId().equals(deliveryId))
                .findFirst()
                .orElseThrow();
    }

    /**
     * Makes the claim of a delivery that is in flight run out, as time does to a claim whose
     * attempt never stores a result.
     */
    public void letTheClaimRunOut(UUID deliveryId) {
        int changed =
                jdbc.sql(
                                """
                                UPDATE deliveries
                                SET locked_until = now() - interval '1 millisecond'
                                WHERE id = ? AND state = 'IN_FLIGHT'
                                """)
                        .param(deliveryId)
                        .update();
        if (changed != 1) {
            throw new AssertionError("Delivery " + deliveryId + " is not in flight");
        }
    }

    /**
     * The delivery's row as the database has it right now. Two of these are equal when nothing in
     * the row has changed in between.
     */
    public Map<String, Object> deliveryRow(UUID id) {
        return jdbc.sql("SELECT * FROM deliveries WHERE id = ?").param(id).query().singleRow();
    }

    /**
     * Stores the deliveries again, the newest first, so that their order in the table is no longer
     * the order of their ids. A query that returns rows oldest first only because they happen to
     * lie that way shows then.
     */
    public void storeDeliveriesAgainNewestFirst(List<UUID> ids) {
        for (UUID id : ids.reversed()) {
            jdbc.sql(
                            """
                            WITH taken AS (DELETE FROM deliveries WHERE id = ? RETURNING *)
                            INSERT INTO deliveries SELECT * FROM taken
                            """)
                    .param(id)
                    .update();
        }
    }

    /**
     * Returns once another database session waits for a row that the caller's transaction holds.
     * Fails if the other session finishes instead, because nothing made it wait then.
     */
    public void awaitThatItWaits(Future<?> otherSession) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (sessionsWaitingForALock() == 0) {
            if (otherSession.isDone()) {
                throw new AssertionError("The other session went ahead without waiting");
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("The other session neither finished nor waited");
            }
            Thread.onSpinWait();
        }
    }

    /**
     * How many sessions wait for a lock right now. This reads pg_locks, which is always current.
     * pg_stat_activity is not: inside a transaction, PostgreSQL keeps showing the copy it made when
     * the transaction first looked, so a wait that starts later never shows up there.
     */
    private long sessionsWaitingForALock() {
        return jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted")
                .query(Long.class)
                .single();
    }

    /**
     * Empties every table. For tests that commit their rows, because they go through the real HTTP
     * server or use several threads.
     */
    public void deleteEverything() {
        jdbc.sql("TRUNCATE sources, destinations, users, api_keys, sign_in_attempts CASCADE")
                .update();
    }

    public JsonNode json(String text) {
        return json.readTree(text);
    }
}
