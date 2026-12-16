package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.postfly.StubDestination.never;
import static org.postfly.StubDestination.status;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.ApiException;
import org.postfly.common.JsonFields;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the destinations of the API do that one request after another does not show: changes at the
 * same moment, deliveries while a destination is being changed, and how many database connections a
 * request needs. These tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class DestinationServiceTests {

    @Autowired private DestinationService service;

    @Autowired private DestinationRepository destinations;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private SecretCipher cipher;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private MockMvcTester mvc;

    @Autowired private JsonMapper json;

    private final ExecutorService others = Executors.newVirtualThreadPerTaskExecutor();

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private final StubDestination stub = new StubDestination();

    @BeforeEach
    void startEmpty() {
        data.deleteEverything();
    }

    @AfterEach
    void cleanUp() {
        others.shutdownNow();
        stub.close();
        data.deleteEverything();
    }

    // Changes at the same moment

    /**
     * Each change reads the headers, changes one and writes them all back. Without the lock, the
     * second one would read them before the first one has written, and the first header would be
     * lost.
     */
    @Test
    void twoChangesOfDifferentHeadersAtTheSameMomentBothHold() throws Exception {
        UUID id = data.destination().getId();

        Future<Optional<Destination>> second =
                transaction.execute(tx -> {
                    Destination locked = destinations.lockById(id).orElseThrow();
                    Future<Optional<Destination>> other =
                            others.submit(() ->
                                    service.update(id, fields("{\"headers\": {\"X-B\": \"2\"}}")));
                    data.awaitThatItWaits(other);
                    locked.setHeaders(cipher.encrypt("{\"X-A\":\"1\"}"));
                    destinations.saveAndFlush(locked);
                    return other;
                });

        assertThat(second.get(10, TimeUnit.SECONDS)).isPresent();
        Destination stored = destinations.findById(id).orElseThrow();
        assertThat(cipher.decryptToString(stored.getHeaders()))
                .isEqualTo("{\"X-A\":\"1\",\"X-B\":\"2\"}");
    }

    /**
     * The second change would fit the destination as it was when both began, but not the one that
     * the first change leaves behind: that has 50 headers already.
     */
    @Test
    void changeWaitsForAChangeOfTheSameDestinationThatIsUnderWayAndSeesWhatItDid() {
        UUID id = data.destination().getId();
        StringBuilder fifty = new StringBuilder("{");
        for (int i = 1; i <= 50; i++) {
            fifty.append(i == 1 ? "" : ",").append("\"X-%d\":\"v\"".formatted(i));
        }
        fifty.append("}");

        Future<Optional<Destination>> second =
                transaction.execute(tx -> {
                    Destination locked = destinations.lockById(id).orElseThrow();
                    Future<Optional<Destination>> other =
                            others.submit(() ->
                                    service.update(id, fields("{\"headers\": {\"X-51\": \"v\"}}")));
                    data.awaitThatItWaits(other);
                    locked.setHeaders(cipher.encrypt(fifty.toString()));
                    destinations.saveAndFlush(locked);
                    return other;
                });

        assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .hasMessage("A destination can have up to 50 headers.");
        assertThat(cipher.decryptToString(destinations.findById(id).orElseThrow().getHeaders()))
                .isEqualTo(fifty.toString());
    }

    /** Neither change is lost, although each one writes the whole destination. */
    @Test
    void twoChangesOfDifferentFieldsAtTheSameMomentBothHold() throws Exception {
        UUID id = data.destination().getId();

        Future<Optional<Destination>> second =
                transaction.execute(tx -> {
                    Destination locked = destinations.lockById(id).orElseThrow();
                    Future<Optional<Destination>> other =
                            others.submit(
                                    () -> service.update(id, fields("{\"timeoutMs\": 2500}")));
                    data.awaitThatItWaits(other);
                    locked.rename("Renamed meanwhile");
                    destinations.saveAndFlush(locked);
                    return other;
                });

        assertThat(second.get(10, TimeUnit.SECONDS)).isPresent();
        assertThat(row(id))
                .containsEntry("name", "Renamed meanwhile")
                .containsEntry("timeout_ms", 2500);
    }

    @Test
    void pausingWaitsForAChangeThatIsUnderWayAndKeepsWhatItDid() throws Exception {
        UUID id = data.destination().getId();

        Future<Optional<Destination>> pause =
                transaction.execute(tx -> {
                    Destination locked = destinations.lockById(id).orElseThrow();
                    Future<Optional<Destination>> other =
                            others.submit(() -> service.setPaused(id, true));
                    data.awaitThatItWaits(other);
                    locked.rename("Renamed meanwhile");
                    destinations.saveAndFlush(locked);
                    return other;
                });

        assertThat(pause.get(10, TimeUnit.SECONDS)).isPresent();
        assertThat(row(id))
                .containsEntry("name", "Renamed meanwhile")
                .containsEntry("paused", true);
    }

    @Test
    void deletionWaitsForAChangeThatIsUnderWay() throws Exception {
        UUID id = data.destination().getId();

        Future<Boolean> deletion =
                transaction.execute(tx -> {
                    destinations.lockById(id).orElseThrow();
                    Future<Boolean> other = others.submit(() -> service.delete(id));
                    data.awaitThatItWaits(other);
                    return other;
                });

        assertThat(deletion.get(10, TimeUnit.SECONDS)).isTrue();
        assertThat(destinations.count()).isZero();
    }

    @Test
    void changeOfADestinationThatIsDeletedMeanwhileFindsNoDestination() throws Exception {
        UUID id = data.destination().getId();

        Future<Optional<Destination>> change =
                transaction.execute(tx -> {
                    assertThat(destinations.deleteWithId(id)).isEqualTo(1);
                    Future<Optional<Destination>> other =
                            others.submit(() -> service.update(id, fields("{\"name\": \"b\"}")));
                    data.awaitThatItWaits(other);
                    return other;
                });

        assertThat(change.get(10, TimeUnit.SECONDS)).isEmpty();
        assertThat(destinations.count()).isZero();
    }

    // Deliveries while a destination is being changed

    /** Storing a delivery needs its destination to stay, not to stay as it is. */
    @Test
    void deliveryIsStoredAndClaimedWhileAChangeOfItsDestinationIsUnderWay() {
        Destination destination = data.destination();
        UUID id = destination.getId();
        Source source = data.source("shop");
        Event event = data.event(source);
        var connection = data.connection(source, destination);

        Delivery claimed =
                transaction.execute(tx -> {
                    Destination locked = destinations.lockById(id).orElseThrow();
                    locked.rename("Renamed meanwhile");
                    destinations.saveAndFlush(locked);
                    Future<Delivery> other =
                            others.submit(() -> {
                                data.delivery(event, connection);
                                return deliveries
                                        .claimDue(10, Duration.ofSeconds(30), Map.of())
                                        .getFirst();
                            });
                    try {
                        return other.get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new AssertionError("The delivery waited for the change", e);
                    }
                });

        assertThat(claimed.getAttemptCount()).isEqualTo(1);
    }

    // Reading and deleting, where no HTTP is needed to show it

    @Test
    void findOfADestinationThatDoesNotExistIsEmpty() {
        assertThat(service.find(UUID.randomUUID())).isEmpty();
        assertThat(service.find(null)).isEmpty();
        assertThat(service.test(UUID.randomUUID())).isEmpty();
    }

    @Test
    void deletingADestinationInUseIsTheCallersToFixAndNotAFault() {
        Destination destination = data.destination();
        data.connection(data.source("shop"), destination);

        assertThatThrownBy(() -> service.delete(destination.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessage(
                        "A connection still uses this destination. Delete its connections first.");
        assertThat(destinations.count()).isEqualTo(1);
    }

    // Database connections

    /**
     * A request that holds one connection and waits for a second one stops everything, once as many
     * such requests arrive as the pool has connections. With a pool of one connection left, such a
     * request would not be answered at all.
     */
    @Test
    void requestsAboutDestinationsNeedNoMoreThanOneDatabaseConnectionAtATime() throws Exception {
        Cookie session = TestAdmin.setUp(mvc);
        String key = TestAdmin.createKey(mvc, session);
        Map<String, Object> settings = SecondPostfly.settings(database);
        // Two, because the start needs two at once. This test keeps one of them.
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                Connection kept = postfly.getBean(DataSource.class).getConnection()) {
            URI base =
                    URI.create(
                            "http://127.0.0.1:"
                                    + postfly.getEnvironment()
                                            .getRequiredProperty("local.server.port"));

            HttpResponse<String> created =
                    send(
                            key,
                            "POST",
                            base.resolve("/api/destinations"),
                            """
                            {"name": "Billing", "url": "%s", "headers": {"X-A": "1"},
                             "signingSecret": "0123456789abcdef"}
                            """
                                    .formatted(stub.url("/hooks")));
            assertThat(created.statusCode()).isEqualTo(201);
            String id = json.readTree(created.body()).get("id").asString();
            URI destination = base.resolve("/api/destinations/" + id);

            assertThat(send(key, "GET", base.resolve("/api/destinations"), null).statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "GET", destination, null).statusCode()).isEqualTo(200);
            assertThat(
                            send(key, "PATCH", destination, "{\"headers\": {\"X-B\": \"2\"}}")
                                    .statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "PATCH", destination, "{\"name\": \"\"}").statusCode())
                    .isEqualTo(400);
            assertThat(send(key, "POST", URI.create(destination + "/pause"), null).statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "POST", URI.create(destination + "/resume"), null).statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "POST", URI.create(destination + "/test"), null).statusCode())
                    .isEqualTo(200);
            data.connection(
                    data.source("shop"), destinations.findById(UUID.fromString(id)).orElseThrow());
            assertThat(send(key, "DELETE", destination, null).statusCode())
                    .as("a destination that is in use")
                    .isEqualTo(409);
            jdbc.sql("DELETE FROM connections").update();
            assertThat(send(key, "DELETE", destination, null).statusCode()).isEqualTo(204);
            assertThat(send(key, "DELETE", destination, null).statusCode()).isEqualTo(404);
            assertThat(kept.isValid(1)).isTrue();
        }
    }

    /**
     * A destination can take its whole timeout to answer. A test request that held on to a
     * connection for that long would keep it from every other request.
     */
    @Test
    void testRequestHoldsNoDatabaseConnectionWhileItWaitsForTheDestination() throws Exception {
        Cookie session = TestAdmin.setUp(mvc);
        String key = TestAdmin.createKey(mvc, session);
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");
        stub.answer(never(), status(200));

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                Connection kept = postfly.getBean(DataSource.class).getConnection()) {
            URI base =
                    URI.create(
                            "http://127.0.0.1:"
                                    + postfly.getEnvironment()
                                            .getRequiredProperty("local.server.port"));
            HttpResponse<String> created =
                    send(
                            key,
                            "POST",
                            base.resolve("/api/destinations"),
                            "{\"name\": \"Slow\", \"url\": \"%s\", \"timeoutMs\": 4000}"
                                    .formatted(stub.url("/hooks")));
            URI destination =
                    base.resolve(
                            "/api/destinations/"
                                    + json.readTree(created.body()).get("id").asString());

            CompletableFuture<HttpResponse<String>> test =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return send(
                                            key, "POST", URI.create(destination + "/test"), null);
                                } catch (Exception e) {
                                    throw new IllegalStateException(e);
                                }
                            },
                            others);
            awaitThatTheStubHasARequest();

            assertThat(send(key, "GET", destination, null).statusCode())
                    .as("answered while the test request waits for the destination")
                    .isEqualTo(200);
            assertThat(test).as("the test request is still waiting").isNotDone();
            JsonNode result = json.readTree(test.get(10, TimeUnit.SECONDS).body());
            assertThat(result.get("error").asString())
                    .isEqualTo("The destination did not answer within 4000 ms.");
            assertThat(kept.isValid(1)).isTrue();
        }
    }

    // Helpers

    private void awaitThatTheStubHasARequest() {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (stub.requests().isEmpty()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("The test request did not reach the destination");
            }
            Thread.onSpinWait();
        }
    }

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

    private JsonFields fields(String body) {
        return JsonFields.of(json.readTree(body), DestinationService.FIELDS);
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT name, timeout_ms, paused FROM destinations WHERE id = ?")
                .param(id)
                .query()
                .singleRow();
    }
}
