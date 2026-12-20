package org.postfly.logging;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.LogLines;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.delivery.Delivery;
import org.postfly.destinations.Destination;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * The ids that the lines of a webhook and of a request of the API have in their log context, which
 * the JSON log shows as fields of their own. The worker's are in {@code DeliveryWorkerTests} and
 * {@code AttemptRunnerTests}.
 */
@IntegrationTest
class LogContextTests {

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Value("${postfly.ingest.max-body-bytes}")
    private int maxBodyBytes;

    private Cookie session;

    private LogLines lines;

    @BeforeEach
    void setUp() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        lines = LogLines.open();
    }

    @AfterEach
    void cleanUp() {
        lines.close();
        data.deleteEverything();
    }

    // Webhooks

    @Test
    void rejectedWebhookHasItsSource() {
        Source source = data.source("orders");

        assertThat(
                        mvc.post()
                                .uri("/in/orders")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(new byte[maxBodyBytes + 1]))
                .hasStatus(HttpStatus.CONTENT_TOO_LARGE);

        assertThat(lines.contextOf("A webhook was rejected"))
                .isEqualTo(Map.of(LogContext.SOURCE_ID, source.getId().toString()));
    }

    /** A connection whose rules cannot be used says so while the webhook is routed. */
    @Test
    void storedWebhookHasItsSourceAndItsEvent() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());
        jdbc.sql(
                        "UPDATE connections SET filter_rules = '[{\"path\": \"$.type\", \"op\":"
                                + " \"nope\", \"value\": \"x\"}]' WHERE id = ?")
                .param(connection.getId())
                .update();

        MvcTestResult result =
                mvc.post()
                        .uri("/in/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\": \"paid\"}")
                        .exchange();

        assertThat(result).hasStatusOk();
        assertThat(lines.contextOf("has filter rules that cannot be used"))
                .isEqualTo(
                        Map.of(
                                LogContext.SOURCE_ID,
                                source.getId().toString(),
                                LogContext.EVENT_ID,
                                result.getResponse().getHeader("Postfly-Event-Id")));
    }

    // Requests of the API, by the id in their URL

    @Test
    void changeOfASourceHasItsId() {
        Source source = data.source("orders");

        assertThat(
                        TestAdmin.signedIn(
                                        mvc.patch().uri("/api/sources/" + source.getId()), session)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"Orders\"}"))
                .hasStatusOk();

        assertThat(lines.contextOf("A source was changed"))
                .isEqualTo(Map.of(LogContext.SOURCE_ID, source.getId().toString()));
    }

    @Test
    void pauseOfADestinationHasItsId() {
        Destination destination = data.destination();

        assertThat(pause(destination)).hasStatusOk();

        assertThat(lines.contextOf("A destination was paused"))
                .isEqualTo(Map.of(LogContext.DESTINATION_ID, destination.getId().toString()));
    }

    @Test
    void replayOfAnEventHasItsId() {
        Source source = data.source("orders");
        data.connection(source, data.destination());
        Event event = data.event(source);

        assertThat(
                        TestAdmin.signedIn(
                                mvc.post().uri("/api/events/" + event.getId() + "/replay"),
                                session))
                .hasStatusOk();

        assertThat(lines.contextOf("was replayed"))
                .isEqualTo(Map.of(LogContext.EVENT_ID, event.getId().toString()));
    }

    @Test
    void retryOfADeliveryHasItsId() {
        UUID failed = failedDeliveryTo(data.destination());

        assertThat(
                        TestAdmin.signedIn(
                                mvc.post().uri("/api/deliveries/" + failed + "/retry"), session))
                .hasStatusOk();

        assertThat(lines.contextOf("was retried as delivery"))
                .isEqualTo(Map.of(LogContext.DELIVERY_ID, failed.toString()));
    }

    /** The destination is in the body, and not in the URL. */
    @Test
    void bulkRetryHasItsDestination() {
        Destination destination = data.destination();
        failedDeliveryTo(destination);

        assertThat(
                        TestAdmin.signedIn(mvc.post().uri("/api/deliveries/bulk-retry"), session)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"destinationId\": \"%s\"}"
                                                .formatted(destination.getId())))
                .hasStatusOk();

        assertThat(lines.contextOf("failed deliveries to destination"))
                .isEqualTo(Map.of(LogContext.DESTINATION_ID, destination.getId().toString()));
    }

    /** A connection is none of the four, so its lines have no id in their context. */
    @Test
    void changeOfAConnectionHasNoId() {
        Connection connection = data.connection(data.source("orders"), data.destination());

        assertThat(
                        TestAdmin.signedIn(
                                        mvc.patch().uri("/api/connections/" + connection.getId()),
                                        session)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"Orders to billing\"}"))
                .hasStatusOk();

        assertThat(lines.contextOf("A connection was changed")).isEmpty();
    }

    /** A thread of the server serves one request after the other. */
    @Test
    void requestHasNoIdsFromBeforeItAndLeavesNoneBehind() {
        Destination destination = data.destination();
        MDC.put(LogContext.SOURCE_ID, UUID.randomUUID().toString());
        MDC.put(LogContext.DESTINATION_ID, UUID.randomUUID().toString());

        assertThat(pause(destination)).hasStatusOk();

        assertThat(lines.contextOf("A destination was paused"))
                .isEqualTo(Map.of(LogContext.DESTINATION_ID, destination.getId().toString()));
        for (String field : LogContext.FIELDS) {
            assertThat(MDC.get(field)).as(field).isNull();
        }
    }

    private MvcTestResult pause(Destination destination) {
        return TestAdmin.signedIn(
                        mvc.post().uri("/api/destinations/" + destination.getId() + "/pause"),
                        session)
                .exchange();
    }

    private UUID failedDeliveryTo(Destination destination) {
        Source source = data.source("failed-" + UUID.randomUUID());
        Delivery delivery = data.delivery(data.event(source), data.connection(source, destination));
        jdbc.sql("UPDATE deliveries SET state = 'FAILED', next_attempt_at = NULL WHERE id = ?")
                .param(delivery.getId())
                .update();
        return delivery.getId();
    }
}
