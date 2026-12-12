package org.postfly.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.RawHttp;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.connections.NewConnection;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.Delivery;
import org.postfly.delivery.DeliveryRepository;
import org.postfly.delivery.DeliveryState;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.NewSource;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.postfly.sources.verify.Hmac;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The ingest endpoint through the real HTTP server, because what the server and the filters in
 * front of the endpoint do to a request is exactly what these tests are about.
 */
@IntegrationTest
class IngestEndpointTests {

    private static final String SECRET = "whsec_correct-horse-battery-staple";
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    @LocalServerPort private int port;

    @Autowired private SourceRepository sources;

    @Autowired private EventRepository events;

    @Autowired private ConnectionRepository connections;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private SecretCipher cipher;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private JsonMapper json;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void postIsStoredWithAByteIdenticalBody() throws Exception {
        Source source = data.source("orders");
        // Not valid UTF-8, with a zero byte, and ending in a newline.
        byte[] body = {'{', '"', 'a', '"', ':', '1', '}', 0, (byte) 0xff, (byte) 0xfe, '\n'};

        HttpResponse<String> response =
                send(
                        request("/in/orders?a=1&b=two%20words&a=3")
                                .header("Content-Type", "application/json; charset=utf-8")
                                .POST(BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/json");
        UUID id = UUID.fromString(json.readTree(response.body()).get("id").stringValue());
        assertThat(response.headers().firstValue("Postfly-Event-Id")).contains(id.toString());
        assertThat(response.headers().firstValue("Postfly-Duplicate")).isEmpty();
        Event event = events.findById(id).orElseThrow();
        assertThat(event.sourceId()).isEqualTo(source.id());
        assertThat(event.method()).isEqualTo("POST");
        assertThat(event.path()).isEqualTo("/in/orders");
        assertThat(event.query()).isEqualTo("a=1&b=two%20words&a=3");
        assertThat(event.body()).isEqualTo(body);
        assertThat(event.contentType()).isEqualTo("application/json; charset=utf-8");
        assertThat(event.verified()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUT", "PATCH"})
    void putAndPatchAreStoredToo(String method) throws Exception {
        data.source("orders");
        byte[] body = "{\"n\": 1}\n".getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(request("/in/orders").method(method, BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(response)).orElseThrow();
        assertThat(event.method()).isEqualTo(method);
        assertThat(event.body()).isEqualTo(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "DELETE", "HEAD"})
    void otherMethodsAreNotAllowed(String method) throws Exception {
        Source source = data.source("orders");

        HttpResponse<String> response =
                send(request("/in/orders").method(method, BodyPublishers.noBody()));

        assertThat(response.statusCode()).isEqualTo(405);
        assertThat(countEvents(source)).isZero();
    }

    /** A form body must not be parsed and put back together: the signature covers the bytes. */
    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH"})
    void formBodyIsStoredAsSent(String method) throws Exception {
        data.source("orders");
        byte[] body =
                "b=2&a=1&a=%20x+y&empty=&_csrf=x&_method=DELETE".getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(
                        request("/in/orders?q=1")
                                .header("Content-Type", "application/x-www-form-urlencoded")
                                .method(method, BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(response)).orElseThrow();
        assertThat(event.method()).isEqualTo(method);
        assertThat(event.body()).isEqualTo(body);
        assertThat(event.contentType()).isEqualTo("application/x-www-form-urlencoded");
    }

    @Test
    void multipartBodyIsStoredAsSent() throws Exception {
        data.source("orders");
        byte[] body =
                ("--xyz\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.txt\"\r\n"
                                + "Content-Type: text/plain\r\n\r\nhello\r\n--xyz--\r\n")
                        .getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(
                        request("/in/orders")
                                .header("Content-Type", "multipart/form-data; boundary=xyz")
                                .POST(BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(events.findById(eventId(response)).orElseThrow().body()).isEqualTo(body);
    }

    @Test
    void bodySentWithoutALengthIsStored() throws Exception {
        data.source("orders");
        byte[] body = new byte[100_000];
        new Random(1).nextBytes(body);

        HttpResponse<String> response = send(request("/in/orders").POST(chunked(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(response)).orElseThrow();
        assertThat(event.body()).isEqualTo(body);
        assertThat(event.headers())
                .as("sent with chunked transfer encoding")
                .anySatisfy(header -> {
                    assertThat(header.name()).isEqualToIgnoringCase("Transfer-Encoding");
                    assertThat(header.value()).isEqualTo("chunked");
                });
    }

    @Test
    void emptyBodyIsStored() throws Exception {
        data.source("orders");

        HttpResponse<String> response = send(request("/in/orders").POST(BodyPublishers.noBody()));

        assertThat(response.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(response)).orElseThrow();
        assertThat(event.body()).isEmpty();
        assertThat(event.query()).isNull();
        assertThat(event.contentType()).isNull();
    }

    @Test
    void headersAreStoredWithTheirCaseAndOrder() throws Exception {
        data.source("orders");
        String request =
                """
                POST /in/orders HTTP/1.1\r
                Host: localhost\r
                X-GitHub-Event: push\r
                x-lowercase: a\r
                X-Repeated: first\r
                Content-Type: text/plain\r
                X-Repeated: second\r
                X-Empty:\r
                Content-Length: 2\r
                Connection: close\r
                \r
                hi\
                """;

        RawHttp.Response response = RawHttp.send(port, RawHttp.bytes(request));

        assertThat(response.status()).isEqualTo(200);
        Event event =
                events.findById(UUID.fromString(response.header("Postfly-Event-Id"))).orElseThrow();
        assertThat(event.headers())
                .containsExactly(
                        new Header("Host", "localhost"),
                        new Header("X-GitHub-Event", "push"),
                        new Header("x-lowercase", "a"),
                        new Header("X-Repeated", "first"),
                        new Header("X-Repeated", "second"),
                        new Header("Content-Type", "text/plain"),
                        new Header("X-Empty", ""),
                        new Header("Content-Length", "2"),
                        new Header("Connection", "close"));
        assertThat(event.body()).isEqualTo("hi".getBytes(StandardCharsets.UTF_8));
    }

    /** UTF-8 text in a header has bytes that Spring Security's request wrapper refuses. */
    @Test
    void headerWithUtf8TextIsStoredAndDoesNotFailTheRequest() throws Exception {
        data.source("orders");
        String shopName =
                new String(
                        "Café – Zürich".getBytes(StandardCharsets.UTF_8),
                        StandardCharsets.ISO_8859_1);
        String request =
                "POST /in/orders HTTP/1.1\r\nHost: localhost\r\nX-Shop-Name: "
                        + shopName
                        + "\r\nX-Tab: a\tb\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";

        RawHttp.Response response = RawHttp.send(port, RawHttp.bytes(request));

        assertThat(response.status()).isEqualTo(200);
        Event event =
                events.findById(UUID.fromString(response.header("Postfly-Event-Id"))).orElseThrow();
        assertThat(event.headers())
                .contains(new Header("X-Shop-Name", shopName), new Header("X-Tab", "a\tb"));
    }

    @Test
    void unknownSlugIs404() throws Exception {
        data.source("orders");

        HttpResponse<String> response =
                send(request("/in/invoices").POST(BodyPublishers.ofString("{}")));

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(json.readTree(response.body()).at("/error/code").stringValue())
                .isEqualTo("source_not_found");
        assertThat(countAllEvents()).isZero();
    }

    @Test
    void disabledSourceIs404AndStoresNothing() throws Exception {
        sources.insert(
                new NewSource(
                        "orders",
                        "Orders",
                        "none",
                        data.json("{}"),
                        null,
                        DedupeMode.NONE,
                        null,
                        false));

        HttpResponse<String> response =
                send(request("/in/orders").POST(BodyPublishers.ofString("{}")));

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(countAllEvents()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/in/orders/extra", "/in/orders/", "/in/", "/in"})
    void otherPathsUnderInAre404(String path) throws Exception {
        data.source("orders");

        HttpResponse<String> response = send(request(path).POST(BodyPublishers.ofString("{}")));

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(countAllEvents()).isZero();
    }

    @Test
    void validSignatureIs200AndStoredAsVerified() throws Exception {
        hmacSource(DedupeMode.NONE);
        byte[] body = "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(
                        request("/in/orders")
                                .header("X-Signature", sign(body))
                                .POST(BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(events.findById(eventId(response)).orElseThrow().verified()).isTrue();
    }

    @Test
    void wrongSignatureIs401AndStoresNothing() throws Exception {
        Source source = hmacSource(DedupeMode.NONE);
        byte[] signed = "{\"amount\": 10}".getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(
                        request("/in/orders")
                                .header("X-Signature", sign(signed))
                                .POST(BodyPublishers.ofString("{\"amount\": 1000}")));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(json.readTree(response.body()).at("/error/code").stringValue())
                .isEqualTo("signature_invalid");
        assertThat(response.body())
                .as("the sender is not told what exactly was wrong")
                .doesNotContain("X-Signature", "does not match");
        assertThat(response.headers().firstValue("Postfly-Event-Id")).isEmpty();
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void missingSignatureIs401AndStoresNothing() throws Exception {
        Source source = hmacSource(DedupeMode.NONE);

        HttpResponse<String> response =
                send(request("/in/orders").POST(BodyPublishers.ofString("{}")));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void sameRequestTwiceIsStoredOnceAndMarkedAsDuplicate() throws Exception {
        Source source = sourceWith(DedupeMode.BODY_HASH);
        byte[] body = "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> first =
                send(request("/in/orders").POST(BodyPublishers.ofByteArray(body)));
        HttpResponse<String> second =
                send(request("/in/orders").POST(BodyPublishers.ofByteArray(body)));

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Postfly-Duplicate")).isEmpty();
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.headers().firstValue("Postfly-Duplicate")).contains("true");
        assertThat(eventId(second)).isEqualTo(eventId(first));
        assertThat(second.headers().firstValue("Postfly-Event-Id"))
                .contains(eventId(first).toString());
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void bodyOfExactlyTheLimitIsStored() throws Exception {
        data.source("orders");
        byte[] body = new byte[MAX_BODY_BYTES];
        new Random(2).nextBytes(body);

        HttpResponse<String> response =
                send(request("/in/orders").POST(BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(events.findById(eventId(response)).orElseThrow().body()).isEqualTo(body);
    }

    @Test
    void bodyOverTheLimitIs413AndStoresNothing() throws Exception {
        Source source = data.source("orders");
        byte[] body = new byte[MAX_BODY_BYTES + 1];

        HttpResponse<String> response =
                send(request("/in/orders").POST(BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(json.readTree(response.body()).at("/error/code").stringValue())
                .isEqualTo("body_too_large");
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void bodyOverTheLimitSentWithoutALengthIs413AndStoresNothing() throws Exception {
        Source source = data.source("orders");
        byte[] body = new byte[MAX_BODY_BYTES + 1];

        HttpResponse<String> response = send(request("/in/orders").POST(chunked(body)));

        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(countEvents(source)).isZero();
    }

    /** Half a body must never be stored as if it were the webhook. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Content-Length: 100\r\n\r\n{\"half\":",
                "Transfer-Encoding: chunked\r\n\r\n8\r\n{\"half\":\r\n",
            })
    void requestThatIsCutShortStoresNothing(String lengthAndPartOfTheBody) throws Exception {
        Source source = data.source("orders");
        String request =
                "POST /in/orders HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                        + lengthAndPartOfTheBody;

        String response = RawHttp.sendAndHangUp(port, RawHttp.bytes(request));

        assertThat(response).doesNotStartWith("HTTP/1.1 200");
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void answerIsJsonWhateverTheSenderAccepts() throws Exception {
        data.source("orders");

        HttpResponse<String> response =
                send(
                        request("/in/orders")
                                .header("Accept", "application/xml, text/plain")
                                .POST(BodyPublishers.ofString("<a/>")));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/json");
    }

    @Test
    void noSessionIsStartedAndNoCookieIsSet() throws Exception {
        data.source("orders");

        HttpResponse<String> response =
                send(request("/in/orders").POST(BodyPublishers.ofString("{}")));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
    }

    @Test
    void secretThatCannotBeDecryptedIs500AndStoresNothing() throws Exception {
        byte[] otherKey = new byte[32];
        Arrays.fill(otherKey, (byte) 9);
        Source source =
                sources.insert(
                        new NewSource(
                                "orders",
                                "Orders",
                                "hmac",
                                data.json("{\"header\": \"X-Signature\"}"),
                                new SecretCipher(new SecretKeySpec(otherKey, "AES"))
                                        .encrypt(SECRET),
                                DedupeMode.NONE,
                                null,
                                true));
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(
                        request("/in/orders")
                                .header("X-Signature", sign(body))
                                .POST(BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("POSTFLY_ENCRYPTION_KEY", "decrypt");
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void deliveriesAreStoredWithTheEvent() throws Exception {
        Source source = data.source("orders");
        Connection everything = data.connection(source, data.destination());
        Connection refunds =
                connections.insert(
                        new NewConnection(
                                source.id(),
                                data.destination().id(),
                                null,
                                data.json(
                                        """
                                        [{"path": "$.type", "op": "eq", "value": "refund"}]
                                        """),
                                data.json("{}"),
                                true));

        HttpResponse<String> response =
                send(request("/in/orders").POST(BodyPublishers.ofString("{\"type\": \"paid\"}")));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(deliveries.findByEventId(eventId(response)))
                .extracting(Delivery::connectionId, Delivery::state)
                .containsExactly(
                        tuple(everything.id(), DeliveryState.PENDING),
                        tuple(refunds.id(), DeliveryState.FILTERED));
    }

    @Test
    void eventIsNotStoredWhenItsDeliveriesCannotBeCreated() throws Exception {
        Source source = data.source("orders");
        data.connection(source, data.destination());
        data.connection(source, data.destination());
        HttpRequest.Builder webhook =
                request("/in/orders").POST(BodyPublishers.ofString("{\"type\": \"paid\"}"));

        HttpResponse<String> refused;
        refuseTheSecondDelivery();
        try {
            refused = send(webhook);
        } finally {
            acceptDeliveriesAgain();
        }

        assertThat(refused.statusCode()).isEqualTo(500);
        assertThat(refused.body()).doesNotContain("refused in this test", "deliveries");
        assertThat(countAllEvents())
                .as("the sender is told to try again, so nothing of the event may stay")
                .isZero();
        assertThat(countAllDeliveries()).isZero();

        HttpResponse<String> retried = send(webhook);

        assertThat(retried.statusCode()).isEqualTo(200);
        assertThat(countAllEvents()).isEqualTo(1);
        assertThat(deliveries.findByEventId(eventId(retried))).hasSize(2);
    }

    /**
     * Makes the database refuse the second delivery of an event, after the event and its first
     * delivery have been written, as a failure in the middle of the work would.
     */
    private void refuseTheSecondDelivery() {
        jdbc.sql(
                        """
                        CREATE FUNCTION refuse_second_delivery() RETURNS trigger
                        LANGUAGE plpgsql AS $$
                        BEGIN
                            IF EXISTS (SELECT 1 FROM deliveries WHERE event_id = NEW.event_id) THEN
                                RAISE EXCEPTION 'refused in this test';
                            END IF;
                            RETURN NEW;
                        END
                        $$
                        """)
                .update();
        jdbc.sql(
                        """
                        CREATE TRIGGER refuse_second_delivery BEFORE INSERT ON deliveries
                        FOR EACH ROW EXECUTE FUNCTION refuse_second_delivery()
                        """)
                .update();
    }

    private void acceptDeliveriesAgain() {
        jdbc.sql("DROP TRIGGER IF EXISTS refuse_second_delivery ON deliveries").update();
        jdbc.sql("DROP FUNCTION IF EXISTS refuse_second_delivery()").update();
    }

    private HttpRequest.Builder request(String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery));
    }

    private HttpResponse<String> send(HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return http.send(request.build(), BodyHandlers.ofString());
    }

    /** A body whose length the client does not know up front, so it is sent in chunks. */
    private static BodyPublisher chunked(byte[] body) {
        return BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body));
    }

    private UUID eventId(HttpResponse<String> response) {
        return UUID.fromString(json.readTree(response.body()).get("id").stringValue());
    }

    private Source hmacSource(DedupeMode dedupeMode) {
        return sources.insert(
                new NewSource(
                        "orders",
                        "Orders",
                        "hmac",
                        data.json("{\"header\": \"X-Signature\"}"),
                        cipher.encrypt(SECRET),
                        dedupeMode,
                        null,
                        true));
    }

    private Source sourceWith(DedupeMode dedupeMode) {
        return sources.insert(
                new NewSource(
                        "orders", "Orders", "none", data.json("{}"), null, dedupeMode, null, true));
    }

    private static String sign(byte[] body) {
        return HexFormat.of()
                .formatHex(
                        Hmac.compute(
                                Hmac.Algorithm.SHA256,
                                SECRET.getBytes(StandardCharsets.UTF_8),
                                body));
    }

    private long countEvents(Source source) {
        return jdbc.sql("SELECT count(*) FROM events WHERE source_id = ?")
                .param(source.id())
                .query(Long.class)
                .single();
    }

    private long countAllEvents() {
        return jdbc.sql("SELECT count(*) FROM events").query(Long.class).single();
    }

    private long countAllDeliveries() {
        return jdbc.sql("SELECT count(*) FROM deliveries").query(Long.class).single();
    }
}
