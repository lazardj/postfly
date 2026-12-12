package org.postfly;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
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

    TestData(
            SourceRepository sources,
            DestinationRepository destinations,
            ConnectionRepository connections,
            EventRepository events,
            DeliveryRepository deliveries,
            JsonMapper json,
            JdbcClient jdbc) {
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
        // Written at once, so that rows which a test stores with SQL can refer to it.
        return destinations.saveAndFlush(new Destination("Billing", "https://example.com/hooks"));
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
        UUID id =
                events.insertUnlessDuplicate(
                                new NewEvent(
                                        source.getId(),
                                        null,
                                        "POST",
                                        "/in/" + source.getSlug(),
                                        null,
                                        List.of(new Header("Content-Type", "application/json")),
                                        "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8),
                                        "application/json",
                                        true))
                        .orElseThrow();
        return events.findById(id).orElseThrow();
    }

    /** A pending delivery of the event through the connection. */
    public Delivery delivery(Event event, Connection connection) {
        return deliveries.insert(
                new NewDelivery(
                        event.getId(),
                        connection.getId(),
                        connection.getDestination().getId(),
                        DeliveryState.PENDING,
                        DeliveryOrigin.INGEST,
                        null));
    }

    /**
     * Empties every table. For tests that commit their rows, because they go through the real HTTP
     * server or use several threads.
     */
    public void deleteEverything() {
        jdbc.sql("TRUNCATE sources, destinations, users, api_keys CASCADE").update();
    }

    public JsonNode json(String text) {
        return json.readTree(text);
    }
}
