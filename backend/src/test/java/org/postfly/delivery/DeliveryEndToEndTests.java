package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.postfly.StubDestination.answer;
import static org.postfly.StubDestination.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.RawHttp;
import org.postfly.StubDestination;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The whole way of an event: a source receives it over HTTP, the worker takes its deliveries off
 * the queue, and a destination on this machine gets the request. Nothing here is put in place of
 * the application's own parts, except that the test starts the worker.
 */
@IntegrationTest
class DeliveryEndToEndTests {

    /** Longer than anything here takes when it works. */
    private static final Duration SOON = Duration.ofSeconds(15);

    @LocalServerPort private int port;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private AttemptRunner runner;

    @Autowired private DeliveryMetrics metrics;

    @Autowired private ConnectionRepository connections;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final List<StubDestination> stubs = new ArrayList<>();
    private DeliveryWorker worker;

    @AfterEach
    void cleanUp() {
        if (worker != null) {
            worker.stop();
        }
        stubs.forEach(StubDestination::close);
        data.deleteEverything();
    }

    @Test
    void eventThatASourceReceivesReachesItsDestinationByteForByte() throws Exception {
        StubDestination stub = stub();
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination(stub.url("/hooks?a=1")));
        // Not valid UTF-8, and JSON that another program would write differently.
        byte[] body = {'{', '"', 'a', '"', ':', ' ', ' ', '1', '}', (byte) 0xff, 0, '\n'};

        UUID eventId = receive("orders", body, "X-GitHub-Event: push");

        Delivery pending = deliveries.findByEventIdOrderById(eventId).getFirst();
        Thread.sleep(200);
        assertThat(stub.connections()).as("receiving an event sends nothing").isZero();
        assertThat(state(pending.getId())).isEqualTo("PENDING");

        startWorker();

        await(() -> state(pending.getId()).equals("SUCCEEDED"), "the event is delivered");
        StubDestination.Request request = stub.request();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.target()).isEqualTo("/hooks?a=1");
        assertThat(request.body()).isEqualTo(body);
        assertThat(request.header("Content-Type")).isEqualTo("application/json");
        assertThat(request.header("X-GitHub-Event")).isEqualTo("push");
        assertThat(request.header("Postfly-Event-Id")).isEqualTo(eventId.toString());
        assertThat(request.header("Postfly-Delivery-Id")).isEqualTo(pending.getId().toString());
        assertThat(request.header("Postfly-Attempt")).isEqualTo("1");
        assertThat(request.header("Idempotency-Key")).isEqualTo(eventId + ":" + connection.getId());
        assertThat(attempts.findByDeliveryId(pending.getId()))
                .extracting(DeliveryAttempt::getStatusCode)
                .containsExactly(200);
    }

    @Test
    void attemptThatFailedIsMadeAgainWhenTheWaitOfThePolicyIsOver() throws Exception {
        StubDestination stub = stub();
        stub.answer(answer(503, "busy"), status(200));
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination(stub.url("/hooks")));
        connection.setRetryPolicy(data.json("{\"schedule\": [\"1s\"], \"jitter\": 0}"));
        connections.saveAndFlush(connection);
        startWorker();

        UUID eventId = receive("orders", bytes("{\"type\": \"test\"}"));

        UUID id = deliveries.findByEventIdOrderById(eventId).getFirst().getId();
        await(() -> state(id).equals("SUCCEEDED"), "the second attempt delivers the event");
        List<DeliveryAttempt> made = attempts.findByDeliveryId(id);
        assertThat(made).extracting(DeliveryAttempt::getStatusCode).containsExactly(503, 200);
        assertThat(Duration.between(made.get(0).getAttemptedAt(), made.get(1).getAttemptedAt()))
                .as("the wait of the policy")
                .isBetween(Duration.ofSeconds(1), Duration.ofSeconds(10));
        assertThat(stub.requests())
                .extracting(request -> request.header("Postfly-Attempt"))
                .containsExactly("1", "2");
        assertThat(stub.requests())
                .extracting(request -> request.header("Idempotency-Key"))
                .containsOnly(eventId + ":" + connection.getId());
    }

    @Test
    void eventGoesToEveryDestinationOfItsSource() throws Exception {
        StubDestination billing = stub();
        StubDestination audit = stub();
        Source source = data.source("orders");
        data.connection(source, data.destination(billing.url("/billing")));
        data.connection(source, data.destination(audit.url("/audit")));
        byte[] body = bytes("{\"type\": \"test\"}");
        startWorker();

        UUID eventId = receive("orders", body);

        await(
                () -> count("state = 'SUCCEEDED'") == 2,
                "the event is delivered to both destinations");
        assertThat(billing.request().body()).isEqualTo(body);
        assertThat(audit.request().body()).isEqualTo(body);
        assertThat(billing.request().header("Postfly-Event-Id")).isEqualTo(eventId.toString());
        assertThat(audit.request().header("Postfly-Event-Id")).isEqualTo(eventId.toString());
        assertThat(billing.request().header("Postfly-Delivery-Id"))
                .isNotEqualTo(audit.request().header("Postfly-Delivery-Id"));
    }

    @Test
    void nothingIsSentToAPausedDestinationUntilItIsResumed() throws Exception {
        StubDestination stub = stub();
        Source source = data.source("orders");
        Destination destination = data.destination(stub.url("/hooks"));
        destination.setPaused(true);
        destinations.saveAndFlush(destination);
        data.connection(source, destination);
        startWorker();

        UUID eventId = receive("orders", bytes("{\"type\": \"test\"}"));

        UUID id = deliveries.findByEventIdOrderById(eventId).getFirst().getId();
        Thread.sleep(400);
        assertThat(stub.connections()).isZero();
        assertThat(state(id)).isEqualTo("PENDING");

        destination.setPaused(false);
        destinations.saveAndFlush(destination);

        await(() -> state(id).equals("SUCCEEDED"), "the event is delivered after the resume");
        assertThat(stub.requests()).hasSize(1);
    }

    /**
     * The crash: an instance of Postfly claims a delivery and is killed before the attempt has a
     * result. Nothing ends that claim but time. An instance that runs after that sends the event.
     */
    @Test
    void deliveryThatAKilledInstanceLeftInFlightIsDeliveredAfterItsClaimHasRunOut()
            throws Exception {
        StubDestination stub = stub();
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination(stub.url("/hooks")));
        byte[] body = bytes("{\"type\": \"test\"}");
        UUID eventId = receive("orders", body);
        UUID id = deliveries.findByEventIdOrderById(eventId).getFirst().getId();
        data.claim(id);
        data.letTheClaimRunOut(id);

        startWorker();

        await(() -> state(id).equals("SUCCEEDED"), "the event is delivered");
        StubDestination.Request request = stub.request();
        assertThat(request.body()).isEqualTo(body);
        assertThat(request.header("Postfly-Attempt"))
                .as("the attempt that was cut off keeps its number")
                .isEqualTo("2");
        assertThat(request.header("Postfly-Delivery-Id")).isEqualTo(id.toString());
        assertThat(request.header("Idempotency-Key")).isEqualTo(eventId + ":" + connection.getId());
        assertThat(attempts.findByDeliveryId(id))
                .extracting(DeliveryAttempt::getAttemptNumber, DeliveryAttempt::getStatusCode)
                .containsExactly(tuple(2, 200));
        Delivery after = deliveries.findById(id).orElseThrow();
        assertThat(after.getAttemptCount()).isEqualTo(2);
        assertThat(after.getLastError()).isNull();
        assertThat(stub.requests()).hasSize(1);
    }

    @Test
    void deliveryThatFailsForGoodIsNotSentAgain() throws Exception {
        StubDestination stub = stub();
        stub.answer(status(410));
        Source source = data.source("orders");
        data.connection(source, data.destination(stub.url("/hooks")));
        startWorker();

        UUID eventId = receive("orders", bytes("{\"type\": \"test\"}"));

        UUID id = deliveries.findByEventIdOrderById(eventId).getFirst().getId();
        await(() -> state(id).equals("FAILED"), "the delivery fails");
        Thread.sleep(300);
        assertThat(stub.requests()).hasSize(1);
        assertThat(attempts.findByDeliveryId(id)).hasSize(1);
    }

    private StubDestination stub() {
        StubDestination stub = new StubDestination();
        stubs.add(stub);
        return stub;
    }

    /** A worker as the application runs it, except that it looks at the queue more often. */
    private void startWorker() {
        worker =
                new DeliveryWorker(
                        deliveries,
                        metrics,
                        runner::run,
                        new WorkerSettings(8, Duration.ofMillis(25), SOON));
        worker.start();
    }

    /**
     * Sends a webhook to the source over HTTP, as a provider does.
     *
     * @return the id of the event that it became
     */
    private UUID receive(String slug, byte[] body, String... headers) throws IOException {
        StringBuilder head =
                new StringBuilder("POST /in/" + slug + " HTTP/1.1\r\nHost: localhost\r\n");
        head.append("Content-Type: application/json\r\n");
        for (String header : headers) {
            head.append(header).append("\r\n");
        }
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        byte[] start = RawHttp.bytes(head.toString());
        byte[] request = new byte[start.length + body.length];
        System.arraycopy(start, 0, request, 0, start.length);
        System.arraycopy(body, 0, request, start.length, body.length);

        RawHttp.Response response = RawHttp.send(port, request);

        assertThat(response.status()).isEqualTo(200);
        return UUID.fromString(response.header("Postfly-Event-Id"));
    }

    private String state(UUID id) {
        return jdbc.sql("SELECT state FROM deliveries WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    private long count(String condition) {
        return jdbc.sql("SELECT count(*) FROM deliveries WHERE " + condition)
                .query(Long.class)
                .single();
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + SOON.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Waited in vain until " + what);
            }
            Thread.sleep(10);
        }
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
