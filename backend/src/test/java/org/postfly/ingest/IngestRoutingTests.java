package org.postfly.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.connections.NewConnection;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryOrigin;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.destinations.Destination;
import org.postfly.events.EventRepository;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.NewSource;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.postfly.sources.verify.Hmac;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** Which deliveries a received webhook gets. */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class IngestRoutingTests {

    private static final String SECRET = "whsec_correct-horse-battery-staple";
    private static final byte[] PAID = bytes("{\"type\": \"invoice.paid\", \"amount\": 1500}");
    private static final String ONLY_PAID =
            "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"invoice.paid\"}]";
    private static final String ONLY_REFUNDS =
            "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"charge.refunded\"}]";

    @Autowired private IngestService ingest;

    @Autowired private SourceRepository sources;

    @Autowired private ConnectionRepository connections;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private EventRepository events;

    @Autowired private SecretCipher cipher;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void sourceWithThreeConnectionsProducesThreeDeliveriesForOneEvent() {
        Source source = data.source("orders");
        Connection first = data.connection(source, data.destination());
        Connection second = data.connection(source, data.destination());
        Connection third = data.connection(source, data.destination());

        UUID eventId = accepted(send("orders", request(PAID)));

        List<Delivery> created = deliveries.findByEventId(eventId);
        assertThat(created)
                .extracting(Delivery::connectionId)
                .containsExactly(first.id(), second.id(), third.id());
        assertThat(created)
                .extracting(Delivery::destinationId)
                .containsExactly(
                        first.destinationId(), second.destinationId(), third.destinationId());
        assertThat(created).allSatisfy(delivery -> assertIsDueNow(delivery, eventId));
        assertThat(countAllDeliveries()).isEqualTo(3);
    }

    @Test
    void everyEventGetsItsOwnDeliveries() {
        Source source = data.source("orders");
        data.connection(source, data.destination());
        data.connection(source, data.destination());

        UUID first = accepted(send("orders", request(PAID)));
        UUID second = accepted(send("orders", request(PAID)));

        assertThat(deliveries.findByEventId(first)).hasSize(2);
        assertThat(deliveries.findByEventId(second)).hasSize(2);
        assertThat(countAllDeliveries()).isEqualTo(4);
    }

    @Test
    void twoConnectionsToTheSameDestinationProduceTwoDeliveries() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        Connection first = data.connection(source, destination);
        Connection second = data.connection(source, destination);

        UUID eventId = accepted(send("orders", request(PAID)));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId)
                .containsExactly(first.id(), second.id());
    }

    @Test
    void sourceWithoutConnectionsStoresTheEventWithoutDeliveries() {
        data.source("orders");

        UUID eventId = accepted(send("orders", request(PAID)));

        assertThat(events.findById(eventId)).isPresent();
        assertThat(countAllDeliveries()).isZero();
    }

    @Test
    void disabledConnectionGetsNoDelivery() {
        Source source = data.source("orders");
        Connection enabled = data.connection(source, data.destination());
        connections.insert(
                new NewConnection(
                        source.id(), data.destination().id(), null, null, retryPolicy(), false));

        UUID eventId = accepted(send("orders", request(PAID)));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId)
                .containsExactly(enabled.id());
        assertThat(countAllDeliveries()).isEqualTo(1);
    }

    @Test
    void disabledConnectionGetsNoDeliveryEvenWhenItsRulesDoNotMatch() {
        Source source = data.source("orders");
        connections.insert(
                new NewConnection(
                        source.id(),
                        data.destination().id(),
                        null,
                        data.json(ONLY_REFUNDS),
                        retryPolicy(),
                        false));

        accepted(send("orders", request(PAID)));

        assertThat(countAllDeliveries()).isZero();
    }

    @Test
    void connectionsOfOtherSourcesGetNoDelivery() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination destination = data.destination();
        Connection ofOrders = data.connection(orders, destination);
        data.connection(invoices, destination);

        UUID eventId = accepted(send("orders", request(PAID)));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId)
                .containsExactly(ofOrders.id());
        assertThat(countAllDeliveries()).isEqualTo(1);
    }

    @Test
    void eventThatDoesNotMatchTheRulesIsStoredAsFiltered() {
        Source source = data.source("orders");
        Connection connection = connectionWithRules(source, ONLY_REFUNDS);

        UUID eventId = accepted(send("orders", request(PAID)));

        Delivery delivery = onlyDelivery(eventId);
        assertThat(delivery.connectionId()).isEqualTo(connection.id());
        assertThat(delivery.destinationId()).isEqualTo(connection.destinationId());
        assertThat(delivery.state()).isEqualTo(DeliveryState.FILTERED);
        assertThat(delivery.origin()).isEqualTo(DeliveryOrigin.INGEST);
        assertThat(delivery.nextAttemptAt()).as("a filtered delivery is never due").isNull();
        assertThat(delivery.attemptCount()).isZero();
        assertThat(delivery.replayOf()).isNull();
    }

    @Test
    void eventThatMatchesTheRulesIsDueNow() {
        Source source = data.source("orders");
        connectionWithRules(source, ONLY_PAID);

        UUID eventId = accepted(send("orders", request(PAID)));

        assertIsDueNow(onlyDelivery(eventId), eventId);
    }

    @Test
    void everyConnectionIsCheckedAgainstItsOwnRules() {
        Source source = data.source("orders");
        Connection paid = connectionWithRules(source, ONLY_PAID);
        Connection refunds = connectionWithRules(source, ONLY_REFUNDS);
        Connection everything = data.connection(source, data.destination());
        Connection large =
                connectionWithRules(
                        source,
                        """
                        [
                          {"path": "$.type", "op": "eq", "value": "invoice.paid"},
                          {"path": "$.amount", "op": "gt", "value": 5000}
                        ]
                        """);

        UUID eventId = accepted(send("orders", request(PAID)));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId, Delivery::state)
                .containsExactly(
                        tuple(paid.id(), DeliveryState.PENDING),
                        tuple(refunds.id(), DeliveryState.FILTERED),
                        tuple(everything.id(), DeliveryState.PENDING),
                        tuple(large.id(), DeliveryState.FILTERED));
    }

    @Test
    void rulesAreCheckedAgainstTheHeadersOfTheRequest() {
        Source source = data.source("orders");
        connectionWithRules(
                source, "[{\"header\": \"X-GitHub-Event\", \"op\": \"eq\", \"value\": \"push\"}]");

        UUID push = accepted(send("orders", request(PAID, new Header("x-github-event", "push"))));
        UUID ping = accepted(send("orders", request(PAID, new Header("X-GitHub-Event", "ping"))));
        UUID none = accepted(send("orders", request(PAID)));

        assertThat(onlyDelivery(push).state()).isEqualTo(DeliveryState.PENDING);
        assertThat(onlyDelivery(ping).state()).isEqualTo(DeliveryState.FILTERED);
        assertThat(onlyDelivery(none).state()).isEqualTo(DeliveryState.FILTERED);
    }

    @Test
    void bodyThatIsNotJsonIsFilteredByRulesAboutTheBodyOnly() {
        Source source = data.source("orders");
        Connection byBody = connectionWithRules(source, ONLY_PAID);
        Connection byHeader =
                connectionWithRules(
                        source, "[{\"header\": \"X-Kind\", \"op\": \"eq\", \"value\": \"form\"}]");
        Connection everything = data.connection(source, data.destination());
        byte[] form = bytes("type=invoice.paid&amount=1500");

        UUID eventId = accepted(send("orders", request(form, new Header("X-Kind", "form"))));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId, Delivery::state)
                .containsExactly(
                        tuple(byBody.id(), DeliveryState.FILTERED),
                        tuple(byHeader.id(), DeliveryState.PENDING),
                        tuple(everything.id(), DeliveryState.PENDING));
    }

    @Test
    void emptyBodyIsDeliveredThroughConnectionsWithoutRules() {
        Source source = data.source("orders");
        Connection everything = data.connection(source, data.destination());
        Connection byBody = connectionWithRules(source, ONLY_PAID);

        UUID eventId = accepted(send("orders", request(new byte[0])));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId, Delivery::state)
                .containsExactly(
                        tuple(everything.id(), DeliveryState.PENDING),
                        tuple(byBody.id(), DeliveryState.FILTERED));
    }

    @Test
    void checkingTheRulesDoesNotChangeTheStoredBody() {
        Source source = data.source("orders");
        connectionWithRules(source, ONLY_PAID);
        // Valid JSON that would not survive being parsed and written again.
        byte[] body =
                bytes("{ \"type\" :\t\"invoice.paid\", \"amount\": 1.50e3, \"a\": 1, \"a\": 2 }\n");

        UUID eventId = accepted(send("orders", request(body)));

        assertThat(events.findById(eventId).orElseThrow().body()).isEqualTo(body);
        assertThat(onlyDelivery(eventId).state()).isEqualTo(DeliveryState.PENDING);
    }

    @Test
    void duplicateGetsNoNewDeliveries() {
        Source source =
                sources.insert(
                        new NewSource(
                                "orders",
                                "Orders",
                                "none",
                                data.json("{}"),
                                null,
                                DedupeMode.BODY_HASH,
                                null,
                                true));
        data.connection(source, data.destination());
        data.connection(source, data.destination());

        UUID eventId = accepted(send("orders", request(PAID)));
        IngestResult second = send("orders", request(PAID));

        assertThat(second).isEqualTo(new IngestResult.Duplicate(eventId));
        assertThat(deliveries.findByEventId(eventId)).hasSize(2);
        assertThat(countAllDeliveries()).isEqualTo(2);
    }

    @Test
    void rejectedWebhookGetsNoDeliveries() {
        Source source =
                sources.insert(
                        new NewSource(
                                "orders",
                                "Orders",
                                "hmac",
                                data.json("{\"header\": \"X-Signature\"}"),
                                cipher.encrypt(SECRET),
                                DedupeMode.NONE,
                                null,
                                true));
        data.connection(source, data.destination());

        IngestResult wrong = send("orders", request(PAID, new Header("X-Signature", "00")));
        IngestResult right = send("orders", request(PAID, new Header("X-Signature", sign(PAID))));

        assertThat(wrong).isInstanceOf(IngestResult.Rejected.class);
        assertThat(deliveries.findByEventId(accepted(right))).hasSize(1);
        assertThat(countAllDeliveries()).isEqualTo(1);
    }

    @Test
    void storedRulesThatCannotBeUsedFilterTheEventAndAreReported(CapturedOutput output) {
        Source source = data.source("orders");
        // Rules are checked before they are saved. These get past that, as a row changed by hand
        // or written by another version of Postfly would.
        Connection broken =
                connectionWithRules(
                        source, "[{\"path\": \"$.type\", \"op\": \"matches\", \"value\": \"x\"}]");
        Connection fine = data.connection(source, data.destination());
        byte[] body = bytes("{\"type\": \"invoice.paid\", \"card\": \"4242-secret-in-the-body\"}");

        UUID eventId = accepted(send("orders", request(body)));

        assertThat(deliveries.findByEventId(eventId))
                .extracting(Delivery::connectionId, Delivery::state)
                .containsExactly(
                        tuple(broken.id(), DeliveryState.FILTERED),
                        tuple(fine.id(), DeliveryState.PENDING));
        assertThat(output.getOut())
                .contains("WARN")
                .contains("Connection " + broken.id() + " has filter rules that cannot be used")
                .contains("Rule 1: \"op\" must be one of")
                .doesNotContain("4242-secret-in-the-body");
    }

    @Test
    void rulesThatAreNotAListFilterTheEventToo(CapturedOutput output) {
        Source source = data.source("orders");
        Connection broken = connectionWithRules(source, "{\"path\": \"$.type\"}");

        UUID eventId = accepted(send("orders", request(PAID)));

        assertThat(onlyDelivery(eventId).state()).isEqualTo(DeliveryState.FILTERED);
        assertThat(output.getOut()).contains("Connection " + broken.id());
    }

    private void assertIsDueNow(Delivery delivery, UUID eventId) {
        assertThat(delivery.eventId()).isEqualTo(eventId);
        assertThat(delivery.state()).isEqualTo(DeliveryState.PENDING);
        assertThat(delivery.origin()).isEqualTo(DeliveryOrigin.INGEST);
        assertThat(delivery.nextAttemptAt())
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(delivery.attemptCount()).isZero();
        assertThat(delivery.lockedUntil()).isNull();
        assertThat(delivery.replayOf()).isNull();
    }

    /** Stores the rules as they are, without the check that saving a connection normally does. */
    private Connection connectionWithRules(Source source, String rules) {
        return connections.insert(
                new NewConnection(
                        source.id(),
                        data.destination().id(),
                        null,
                        data.json(rules),
                        retryPolicy(),
                        true));
    }

    private JsonNode retryPolicy() {
        return data.json("{\"maxAttempts\": 8}");
    }

    private Delivery onlyDelivery(UUID eventId) {
        List<Delivery> found = deliveries.findByEventId(eventId);
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private IngestResult send(String slug, ReceivedRequest request) {
        return ingest.ingest(ingest.findSource(slug).orElseThrow(), request);
    }

    private static ReceivedRequest request(byte[] body, Header... headers) {
        return new ReceivedRequest(
                "POST", "/in/orders", null, List.of(headers), body, "application/json");
    }

    private static UUID accepted(IngestResult result) {
        assertThat(result).isInstanceOf(IngestResult.Accepted.class);
        return ((IngestResult.Accepted) result).eventId();
    }

    private static String sign(byte[] body) {
        return HexFormat.of()
                .formatHex(
                        Hmac.compute(
                                Hmac.Algorithm.SHA256,
                                SECRET.getBytes(StandardCharsets.UTF_8),
                                body));
    }

    private long countAllDeliveries() {
        return jdbc.sql("SELECT count(*) FROM deliveries").query(Long.class).single();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
