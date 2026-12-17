package org.postfly.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postfly.Fixtures;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.crypto.SecretCipher;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.postfly.sources.verify.Hmac;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Webhooks in the format of each supported provider, sent to the real HTTP server: the whole way
 * from the request to the stored event.
 */
@IntegrationTest
class ProviderWebhookTests {

    private static final String GITHUB_SECRET = "postfly-github-fixture-secret";
    private static final byte[] GITHUB_PING = Fixtures.bytes("github/ping.json");
    // Made with OpenSSL, see GitHubVerifierTests.
    private static final String GITHUB_PING_SIGNATURE =
            "sha256=65fa9538aa0ed9b9db12ea5e545d021ce05f04c452d002603b86c060488ebb02";
    private static final String GITHUB_DELIVERY = "72d3162e-cc78-11e3-81ab-4c9367dc0958";

    private static final String STRIPE_SECRET = "whsec_postfly_fixture_secret";
    private static final byte[] STRIPE_EVENT =
            Fixtures.bytes("stripe/payment_intent.succeeded.json");
    private static final String STRIPE_EVENT_ID = "evt_1PostflyFixture0000000001";

    @LocalServerPort private int port;

    @Autowired private SourceRepository sources;

    @Autowired private EventRepository events;

    @Autowired private SecretCipher cipher;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void githubDeliveryIsVerifiedAndStoredUnderItsDeliveryId() throws Exception {
        Source source = githubSource();

        HttpResponse<String> response = send(githubPing(GITHUB_DELIVERY, GITHUB_PING));

        assertThat(response.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(response)).orElseThrow();
        assertThat(event.getSource().getId()).isEqualTo(source.getId());
        assertThat(event.isVerified()).isTrue();
        assertThat(event.getDedupeKey()).isEqualTo(GITHUB_DELIVERY);
        assertThat(event.getBody()).isEqualTo(GITHUB_PING);
    }

    /** GitHub sends a redelivery with the id of the first delivery. */
    @Test
    void githubRedeliveryIsADuplicate() throws Exception {
        Source source = githubSource();

        HttpResponse<String> first = send(githubPing(GITHUB_DELIVERY, GITHUB_PING));
        HttpResponse<String> again = send(githubPing(GITHUB_DELIVERY, GITHUB_PING));

        assertThat(first.headers().firstValue("Postfly-Duplicate")).isEmpty();
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(again.headers().firstValue("Postfly-Duplicate")).contains("true");
        assertThat(eventId(again)).isEqualTo(eventId(first));
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void githubDeliveriesWithDifferentIdsAreDifferentEvents() throws Exception {
        Source source = githubSource();

        send(githubPing(GITHUB_DELIVERY, GITHUB_PING));
        HttpResponse<String> other =
                send(githubPing("9a1e2f6c-cc79-11e3-9f4b-2d1c8a7e5b30", GITHUB_PING));

        assertThat(other.headers().firstValue("Postfly-Duplicate")).isEmpty();
        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void githubDeliveryWithAChangedBodyIs401AndStoresNothing() throws Exception {
        Source source = githubSource();
        byte[] tampered =
                new String(GITHUB_PING, StandardCharsets.UTF_8)
                        .replace("octocat/Hello-World", "mallory/Hello-World")
                        .getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response = send(githubPing(GITHUB_DELIVERY, tampered));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void githubDeliveryWithoutASignatureIs401AndStoresNothing() throws Exception {
        Source source = githubSource();

        HttpResponse<String> response =
                send(
                        request("/in/github")
                                .header("X-GitHub-Delivery", GITHUB_DELIVERY)
                                .header("X-GitHub-Event", "ping")
                                .POST(BodyPublishers.ofByteArray(GITHUB_PING)));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void stripeEventIsVerifiedAndStoredUnderItsEventId() throws Exception {
        Source source = stripeSource("{}");

        HttpResponse<String> response = send(stripeEvent(now() - 2, STRIPE_EVENT));

        assertThat(response.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(response)).orElseThrow();
        assertThat(event.getSource().getId()).isEqualTo(source.getId());
        assertThat(event.isVerified()).isTrue();
        assertThat(event.getDedupeKey()).isEqualTo(STRIPE_EVENT_ID);
        assertThat(event.getBody()).isEqualTo(STRIPE_EVENT);
    }

    /**
     * JSON can write a character that PostgreSQL keeps in no text. An id with it is no reason to
     * lose the webhook, and its retry is still a duplicate.
     */
    @Test
    void stripeEventWhoseIdHasANulCharacterIsStoredAndItsRetryIsADuplicate() throws Exception {
        Source source = stripeSource("{}");
        byte[] body =
                "{\"id\": \"evt_\\u0000odd\", \"type\": \"invoice.paid\"}"
                        .getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> first = send(stripeEvent(now() - 60, body));
        HttpResponse<String> retry = send(stripeEvent(now() - 1, body));

        assertThat(first.statusCode()).isEqualTo(200);
        Event event = events.findById(eventId(first)).orElseThrow();
        assertThat(event.getBody()).isEqualTo(body);
        assertThat(event.getDedupeKey()).startsWith("sha256:");
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.headers().firstValue("Postfly-Duplicate")).contains("true");
        assertThat(countEvents(source)).isEqualTo(1);
    }

    /** Stripe signs every attempt anew: a retry has another header and the same body. */
    @Test
    void stripeRetryIsADuplicate() throws Exception {
        Source source = stripeSource("{}");

        HttpResponse<String> first = send(stripeEvent(now() - 60, STRIPE_EVENT));
        HttpResponse<String> retry = send(stripeEvent(now() - 1, STRIPE_EVENT));

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Postfly-Duplicate")).isEmpty();
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.headers().firstValue("Postfly-Duplicate")).contains("true");
        assertThat(eventId(retry)).isEqualTo(eventId(first));
        assertThat(countEvents(source)).isEqualTo(1);
    }

    /** A correctly signed webhook that someone captured and sends again later. */
    @Test
    void stripeEventWithAnOldTimestampIs401AndStoresNothing() throws Exception {
        Source source = stripeSource("{}");

        HttpResponse<String> response = send(stripeEvent(now() - 600, STRIPE_EVENT));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void stripeToleranceIsTakenFromTheSource() throws Exception {
        Source source = stripeSource("{\"toleranceSeconds\": 3600}");

        HttpResponse<String> response = send(stripeEvent(now() - 600, STRIPE_EVENT));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void stripeEventWithAChangedBodyIs401AndStoresNothing() throws Exception {
        Source source = stripeSource("{}");
        long timestamp = now();
        String signature = stripeSignature(timestamp, STRIPE_EVENT);
        byte[] tampered =
                new String(STRIPE_EVENT, StandardCharsets.UTF_8)
                        .replace("\"amount\": 2000", "\"amount\": 2")
                        .getBytes(StandardCharsets.UTF_8);

        HttpResponse<String> response =
                send(
                        request("/in/stripe")
                                .header("Content-Type", "application/json; charset=utf-8")
                                .header("Stripe-Signature", signature)
                                .POST(BodyPublishers.ofByteArray(tampered)));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(countEvents(source)).isZero();
    }

    private Source stripeSource(String config) {
        return data.source(
                "stripe",
                "Stripe",
                "stripe",
                data.json(config),
                cipher.encrypt(STRIPE_SECRET),
                DedupeMode.PROVIDER_ID,
                null,
                true);
    }

    private HttpRequest.Builder stripeEvent(long timestamp, byte[] body) {
        return request("/in/stripe")
                .header("User-Agent", "Stripe/1.0 (+https://stripe.com/docs/webhooks)")
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Stripe-Signature", stripeSignature(timestamp, body))
                .POST(BodyPublishers.ofByteArray(body));
    }

    /**
     * Signed here, because the application checks the timestamp against the real time. That the
     * verifier computes the signature the way Stripe does is what StripeVerifierTests shows.
     */
    private static String stripeSignature(long timestamp, byte[] body) {
        byte[] signature =
                Hmac.compute(
                        Hmac.Algorithm.SHA256,
                        STRIPE_SECRET.getBytes(StandardCharsets.UTF_8),
                        (timestamp + ".").getBytes(StandardCharsets.UTF_8),
                        body);
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(signature);
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private Source githubSource() {
        return data.source(
                "github",
                "GitHub",
                "github",
                data.json("{}"),
                cipher.encrypt(GITHUB_SECRET),
                DedupeMode.PROVIDER_ID,
                null,
                true);
    }

    private HttpRequest.Builder githubPing(String deliveryId, byte[] body) {
        return request("/in/github")
                .header("User-Agent", "GitHub-Hookshot/044aadd")
                .header("Content-Type", "application/json")
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "ping")
                .header("X-GitHub-Hook-ID", "292430182")
                .header("X-Hub-Signature-256", GITHUB_PING_SIGNATURE)
                .POST(BodyPublishers.ofByteArray(body));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return http.send(request.build(), BodyHandlers.ofString());
    }

    private static UUID eventId(HttpResponse<String> response) {
        return UUID.fromString(response.headers().firstValue("Postfly-Event-Id").orElseThrow());
    }

    private long countEvents(Source source) {
        return jdbc.sql("SELECT count(*) FROM events WHERE source_id = ?")
                .param(source.getId())
                .query(Long.class)
                .single();
    }
}
