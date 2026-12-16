package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * What {@link ConnectionService} does that a request over HTTP does not show: a source or a
 * destination that goes away while a connection to it is created, ids that are not there, and how
 * many database connections a request needs. What a request shows is in {@link
 * ConnectionEndpointTests} and {@link ConnectionChangeTests}. These tests commit their rows and
 * clean up afterwards.
 */
@IntegrationTest
class ConnectionServiceTests {

    @Autowired private ConnectionService service;

    @Autowired private ConnectionRepository connections;

    @Autowired private SourceRepository sources;

    @Autowired private DestinationRepository destinations;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private MockMvcTester mvc;

    @Autowired private JsonMapper json;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void startEmpty() {
        data.deleteEverything();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // A source or a destination that goes away while a connection to it is created

    /**
     * The source is deleted between the check and the insert. That moment cannot be hit on purpose,
     * so the check is made to say that a source exists that the database does not have any more.
     */
    @Test
    void refusesWhenTheSourceDisappearsWhileTheConnectionIsCreated() {
        Source gone = data.source("orders");
        Destination destination = data.destination();
        jdbc.sql("DELETE FROM sources WHERE id = ?").param(gone.getId()).update();
        SourceRepository claimsItExists = mock(SourceRepository.class);
        when(claimsItExists.findById(any())).thenReturn(Optional.of(gone));
        ConnectionService racing =
                new ConnectionService(connections, claimsItExists, destinations, transaction);

        assertThatThrownBy(() -> racing.create(newOne(gone.getId(), destination.getId())))
                .isInstanceOfSatisfying(
                        InvalidInputException.class, e -> assertThat(e.field()).isNull())
                .hasMessage("The source or the destination does not exist any more.");
        assertThat(connections.count()).isZero();
    }

    @Test
    void refusesWhenTheDestinationDisappearsWhileTheConnectionIsCreated() {
        Source source = data.source("orders");
        Destination gone = data.destination();
        jdbc.sql("DELETE FROM destinations WHERE id = ?").param(gone.getId()).update();
        DestinationRepository claimsItExists = mock(DestinationRepository.class);
        when(claimsItExists.findById(any())).thenReturn(Optional.of(gone));
        ConnectionService racing =
                new ConnectionService(connections, sources, claimsItExists, transaction);

        assertThatThrownBy(() -> racing.create(newOne(source.getId(), gone.getId())))
                .isInstanceOfSatisfying(
                        InvalidInputException.class, e -> assertThat(e.field()).isNull())
                .hasMessage("The source or the destination does not exist any more.");
        assertThat(connections.count()).isZero();
    }

    // Ids that are not there

    @Test
    void findOfAConnectionThatDoesNotExistIsEmpty() {
        data.connection(data.source("orders"), data.destination());

        assertThat(service.find(UUID.randomUUID())).isEmpty();
        assertThat(service.find(null)).isEmpty();
    }

    @Test
    void changeOfAConnectionThatDoesNotExistIsEmptyAndChangesNoOther() {
        UUID kept = data.connection(data.source("orders"), data.destination()).getId();

        assertThat(service.update(UUID.randomUUID(), change("{\"enabled\": false}"))).isEmpty();
        assertThat(service.update(null, change("{\"enabled\": false}"))).isEmpty();
        assertThat(connections.findById(kept).orElseThrow().isEnabled()).isTrue();
    }

    @Test
    void deletionOfAConnectionThatDoesNotExistSaysSoAndDeletesNoOther() {
        UUID kept = data.connection(data.source("orders"), data.destination()).getId();

        assertThat(service.delete(UUID.randomUUID())).isFalse();
        assertThat(service.delete(null)).isFalse();
        assertThat(connections.findById(kept)).isPresent();
        assertThat(service.delete(kept)).isTrue();
        assertThat(service.delete(kept)).as("already gone").isFalse();
    }

    // Database connections

    /**
     * A request that holds one connection and waits for a second one stops everything, once as many
     * such requests arrive as the pool has connections. With a pool of one connection left, such a
     * request would not be answered at all.
     */
    @Test
    void requestsAboutConnectionsNeedNoMoreThanOneDatabaseConnectionAtATime() throws Exception {
        Cookie session = TestAdmin.setUp(mvc);
        String key = TestAdmin.createKey(mvc, session);
        Source source = data.source("orders");
        Destination destination = data.destination();
        Map<String, Object> settings = SecondPostfly.settings(database);
        // Two, because the start needs two at once. This test keeps one of them.
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                java.sql.Connection kept = postfly.getBean(DataSource.class).getConnection()) {
            URI base =
                    URI.create(
                            "http://127.0.0.1:"
                                    + postfly.getEnvironment()
                                            .getRequiredProperty("local.server.port"));
            URI all = base.resolve("/api/connections");

            HttpResponse<String> created =
                    send(
                            key,
                            "POST",
                            all,
                            """
                            {"sourceId": "%s", "destinationId": "%s", "name": "Paid invoices",
                             "filterRules": [{"path": "$.type", "op": "eq", "value": "paid"}],
                             "retryPolicy": {"maxAttempts": 3}}
                            """
                                    .formatted(source.getId(), destination.getId()));
            assertThat(created.statusCode()).isEqualTo(201);
            URI connection =
                    base.resolve(
                            "/api/connections/"
                                    + json.readTree(created.body()).get("id").asString());

            assertThat(send(key, "POST", all, "{\"sourceId\": \"%s\"}".formatted(source.getId())))
                    .as("a connection that cannot be created")
                    .extracting(HttpResponse::statusCode)
                    .isEqualTo(400);
            assertThat(send(key, "GET", all, null).statusCode()).isEqualTo(200);
            assertThat(send(key, "GET", URI.create(all + "?source=" + source.getId()), null).body())
                    .contains("Paid invoices");
            assertThat(
                            send(
                                            key,
                                            "GET",
                                            URI.create(
                                                    all
                                                            + "?source="
                                                            + source.getId()
                                                            + "&destination="
                                                            + destination.getId()),
                                            null)
                                    .body())
                    .contains("Paid invoices");
            assertThat(send(key, "GET", connection, null).statusCode()).isEqualTo(200);
            assertThat(send(key, "PATCH", connection, "{\"enabled\": false}").statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "PATCH", connection, "{\"enabled\": null}").statusCode())
                    .isEqualTo(400);
            assertThat(send(key, "DELETE", connection, null).statusCode()).isEqualTo(204);
            assertThat(send(key, "DELETE", connection, null).statusCode()).isEqualTo(404);
            assertThat(send(key, "PATCH", connection, "{\"enabled\": true}").statusCode())
                    .isEqualTo(404);
            assertThat(kept.isValid(1)).isTrue();
        }
    }

    // Helpers

    private HttpResponse<String> send(String key, String method, URI uri, String body)
            throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + key);
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonFields newOne(UUID sourceId, UUID destinationId) {
        return JsonFields.of(
                json.readTree(ConnectionApi.between(sourceId, destinationId)),
                ConnectionService.FIELDS_OF_A_NEW_ONE);
    }

    private JsonFields change(String body) {
        return JsonFields.of(json.readTree(body), ConnectionService.FIELDS_OF_A_CHANGE);
    }
}
