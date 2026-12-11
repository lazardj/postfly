package org.postfly;

import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.connections.NewConnection;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.destinations.NewDestination;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.NewSource;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.boot.test.context.TestComponent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Creates the rows a test needs but does not care about. Available in every integration test. */
@TestComponent
public class TestData {

    private final SourceRepository sources;
    private final DestinationRepository destinations;
    private final ConnectionRepository connections;
    private final JsonMapper json;

    TestData(
            SourceRepository sources,
            DestinationRepository destinations,
            ConnectionRepository connections,
            JsonMapper json) {
        this.sources = sources;
        this.destinations = destinations;
        this.connections = connections;
        this.json = json;
    }

    /** An enabled source with no verification and no deduplication. */
    public Source source(String slug) {
        return sources.insert(
                new NewSource(
                        slug,
                        "Source " + slug,
                        "none",
                        json("{}"),
                        null,
                        DedupeMode.NONE,
                        null,
                        true));
    }

    /** A destination with no headers and no signing secret. */
    public Destination destination() {
        return destinations.insert(
                new NewDestination(
                        "Billing", "https://example.com/hooks", null, null, 10_000, 5, false));
    }

    /** An enabled connection that matches every event. */
    public Connection connection(Source source, Destination destination) {
        return connections.insert(
                new NewConnection(
                        source.id(),
                        destination.id(),
                        null,
                        null,
                        json("{\"maxAttempts\": 8}"),
                        true));
    }

    public JsonNode json(String text) {
        return json.readTree(text);
    }
}
