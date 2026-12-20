package org.postfly.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.crypto.DecryptionException;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.postfly.events.Event;
import org.postfly.events.EventRepository;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.postfly.sources.verify.Hmac;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class IngestServiceTests {

    private static final String SECRET = "whsec_correct-horse-battery-staple";
    private static final byte[] BODY =
            "{\"type\": \"order.paid\"}".getBytes(StandardCharsets.UTF_8);

    @Autowired private IngestService ingest;

    @Autowired private SourceRepository sources;

    @Autowired private EventRepository events;

    @Autowired private SecretCipher cipher;

    @Autowired private MeterRegistry meters;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void storesTheRequestExactlyAsReceived() {
        Source source = data.source("orders");
        List<Header> headers =
                List.of(
                        new Header("Content-Type", "application/json"),
                        new Header("X-B", "2"),
                        new Header("x-a", "1"),
                        new Header("X-B", "3"));
        // Not valid UTF-8, with a zero byte and a trailing newline.
        byte[] body = {'{', '}', 0, (byte) 0xff, (byte) 0xfe, '\n'};

        IngestResult result =
                send(
                        "orders",
                        new ReceivedRequest(
                                "PUT", "/in/orders", "a=1&b=2", headers, body, "application/json"));

        Event event = events.findById(accepted(result)).orElseThrow();
        assertThat(event.getSource().getId()).isEqualTo(source.getId());
        assertThat(event.getMethod()).isEqualTo("PUT");
        assertThat(event.getPath()).isEqualTo("/in/orders");
        assertThat(event.getQuery()).isEqualTo("a=1&b=2");
        assertThat(event.getHeaders()).containsExactlyElementsOf(headers);
        assertThat(event.getBody()).isEqualTo(body);
        assertThat(event.getContentType()).isEqualTo("application/json");
        assertThat(event.getDedupeKey()).isNull();
    }

    @Test
    void sourceWithoutVerificationStoresEventsAsNotVerified() {
        data.source("orders");

        IngestResult result = send("orders", request(BODY));

        assertThat(events.findById(accepted(result)).orElseThrow().isVerified()).isFalse();
    }

    @Test
    void findsAnEnabledSourceByItsSlug() {
        Source source = data.source("orders");

        assertThat(ingest.findSource("orders")).contains(source);
    }

    @Test
    void findsNoSourceForAnUnknownSlug() {
        data.source("orders");

        assertThat(ingest.findSource("invoices")).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "ab", "Orders", "orders/../x", "orders%20", "orders\n"})
    void findsNoSourceForASlugThatCannotExist(String slug) {
        data.source("orders");

        assertThat(ingest.findSource(slug)).isEmpty();
    }

    @Test
    void findsNoSourceWhenItIsDisabled() {
        data.source(
                "orders", "Orders", "none", data.json("{}"), null, DedupeMode.NONE, null, false);

        assertThat(ingest.findSource("orders")).isEmpty();
    }

    @Test
    void validSignatureIsAcceptedAndStoredAsVerified() {
        hmacSource("orders", DedupeMode.NONE);

        IngestResult result = send("orders", request(BODY, new Header("X-Signature", sign(BODY))));

        assertThat(events.findById(accepted(result)).orElseThrow().isVerified()).isTrue();
    }

    @Test
    void wrongSignatureIsRejectedAndNothingIsStored() {
        Source source = hmacSource("orders", DedupeMode.NONE);
        byte[] otherBody = "{\"type\": \"order.refunded\"}".getBytes(StandardCharsets.UTF_8);

        IngestResult result =
                send("orders", request(otherBody, new Header("X-Signature", sign(BODY))));

        assertThat(result)
                .isEqualTo(
                        new IngestResult.Rejected(
                                "The signature in the X-Signature header does not match"));
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void missingSignatureIsRejectedAndNothingIsStored() {
        Source source = hmacSource("orders", DedupeMode.NONE);

        IngestResult result = send("orders", request(BODY));

        assertThat(result)
                .isEqualTo(new IngestResult.Rejected("The X-Signature header is missing"));
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void sourceWithAnUnknownVerifierRejectsEverything() {
        Source source =
                data.source(
                        "orders",
                        "Orders",
                        "carrier-pigeon",
                        data.json("{}"),
                        null,
                        DedupeMode.NONE,
                        null,
                        true);

        IngestResult result = send("orders", request(BODY));

        assertThat(result)
                .isEqualTo(
                        new IngestResult.Rejected(
                                "The source uses an unknown verifier: carrier-pigeon"));
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void secretThatCannotBeDecryptedFailsTheRequestAndStoresNothing() {
        byte[] otherKey = new byte[32];
        Arrays.fill(otherKey, (byte) 9);
        EncryptedValue foreign =
                new SecretCipher(new SecretKeySpec(otherKey, "AES")).encrypt(SECRET);
        Source source =
                data.source(
                        "orders",
                        "Orders",
                        "hmac",
                        data.json("{\"header\": \"X-Signature\"}"),
                        foreign,
                        DedupeMode.NONE,
                        null,
                        true);

        assertThatThrownBy(
                        () -> send("orders", request(BODY, new Header("X-Signature", sign(BODY)))))
                .isInstanceOf(DecryptionException.class);
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void sameBodyTwiceIsStoredOnceWhenDeduplicatingByBodyHash() {
        Source source = sourceWith("orders", DedupeMode.BODY_HASH, null);

        IngestResult first = send("orders", request(BODY));
        IngestResult second = send("orders", request(BODY));

        assertThat(second).isEqualTo(new IngestResult.Duplicate(accepted(first)));
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void differentBodiesAreDifferentEventsWhenDeduplicatingByBodyHash() {
        Source source = sourceWith("orders", DedupeMode.BODY_HASH, null);
        byte[] withNewline = "{\"type\": \"order.paid\"}\n".getBytes(StandardCharsets.UTF_8);

        IngestResult first = send("orders", request(BODY));
        IngestResult second = send("orders", request(withNewline));

        assertThat(accepted(second)).isNotEqualTo(accepted(first));
        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void sameHeaderValueTwiceIsStoredOnceWhenDeduplicatingByHeader() {
        Source source = sourceWith("orders", DedupeMode.HEADER, "X-Request-Id");
        byte[] otherBody = "{\"retry\": true}".getBytes(StandardCharsets.UTF_8);

        IngestResult first = send("orders", request(BODY, new Header("X-Request-Id", "req_1")));
        IngestResult second =
                send("orders", request(otherBody, new Header("x-request-id", "req_1")));
        IngestResult third = send("orders", request(BODY, new Header("X-Request-Id", "req_2")));

        assertThat(second).isEqualTo(new IngestResult.Duplicate(accepted(first)));
        assertThat(accepted(third)).isNotEqualTo(accepted(first));
        assertThat(events.findById(accepted(first)).orElseThrow().getDedupeKey())
                .isEqualTo("req_1");
        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void requestsWithoutTheDedupeHeaderAreAllStored() {
        Source source = sourceWith("orders", DedupeMode.HEADER, "X-Request-Id");

        send("orders", request(BODY));
        send("orders", request(BODY));

        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void veryLongDedupeHeaderStillDeduplicates() {
        Source source = sourceWith("orders", DedupeMode.HEADER, "X-Request-Id");
        // Random, so PostgreSQL cannot compress it: unshortened, it would not fit in the index.
        byte[] random = new byte[4000];
        new Random(7).nextBytes(random);
        Header longId = new Header("X-Request-Id", HexFormat.of().formatHex(random));

        IngestResult first = send("orders", request(BODY, longId));
        IngestResult second = send("orders", request(BODY, longId));

        assertThat(second).isEqualTo(new IngestResult.Duplicate(accepted(first)));
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void sourceThatDoesNotDeduplicateStoresEveryRequest() {
        Source source = data.source("orders");

        send("orders", request(BODY));
        send("orders", request(BODY));

        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void providerIdModeStoresEveryRequestWhenTheVerifierHasNoIds() {
        Source source = sourceWith("orders", DedupeMode.PROVIDER_ID, null);

        send("orders", request(BODY));
        send("orders", request(BODY));

        assertThat(countEvents(source)).isEqualTo(2);
    }

    @Test
    void sameBodyForTwoSourcesIsTwoEvents() {
        Source orders = sourceWith("orders", DedupeMode.BODY_HASH, null);
        Source invoices = sourceWith("invoices", DedupeMode.BODY_HASH, null);

        IngestResult first = send("orders", request(BODY));
        IngestResult second = send("invoices", request(BODY));

        assertThat(accepted(second)).isNotEqualTo(accepted(first));
        assertThat(countEvents(orders)).isEqualTo(1);
        assertThat(countEvents(invoices)).isEqualTo(1);
    }

    @Test
    void rejectedRequestIsNotRememberedAsADuplicate() {
        Source source = hmacSource("orders", DedupeMode.BODY_HASH);

        send("orders", request(BODY, new Header("X-Signature", "00")));
        IngestResult signed = send("orders", request(BODY, new Header("X-Signature", sign(BODY))));

        assertThat(signed).isInstanceOf(IngestResult.Accepted.class);
        assertThat(countEvents(source)).isEqualTo(1);
    }

    @Test
    void countsWhatBecameOfEachRequest() {
        Source source = hmacSource("metrics-check", DedupeMode.BODY_HASH);
        Header signature = new Header("X-Signature", sign(BODY));

        send("metrics-check", request(BODY, signature));
        send("metrics-check", request(BODY, signature));
        send("metrics-check", request(BODY, signature));
        send("metrics-check", request(BODY));

        assertThat(received(source, "accepted")).isEqualTo(1);
        assertThat(received(source, "duplicate")).isEqualTo(2);
        assertThat(received(source, "rejected")).isEqualTo(1);
    }

    /** A slug is the address that the webhooks of a source are sent to: no label has it. */
    @Test
    void countsBySourceIdAndNeverBySlug() {
        hmacSource("metrics-slug-to-hide", DedupeMode.BODY_HASH);

        send("metrics-slug-to-hide", request(BODY, new Header("X-Signature", sign(BODY))));
        send("metrics-slug-to-hide", request(BODY));

        assertThat(meters.find("postfly.events.received").counters())
                .flatMap(counter -> counter.getId().getTags())
                .noneMatch(tag -> tag.getValue().contains("metrics-slug-to-hide"));
    }

    @Test
    void bodyThatIsTooLargeIsCountedAndLoggedAsRejected(CapturedOutput output) {
        Source source = hmacSource("too-large-to-take", DedupeMode.NONE);

        ingest.refuseTooLarge(source, 1024);

        assertThat(received(source, "rejected")).isEqualTo(1);
        assertThat(received(source, "accepted")).isZero();
        assertThat(output.getOut())
                .contains(
                        "A webhook was rejected (source id %s): The body is larger than 1024 bytes."
                                .formatted(source.getId()))
                .doesNotContain("too-large-to-take");
        assertThat(countEvents(source)).isZero();
    }

    @Test
    void rejectionIsLoggedWithItsReasonButWithoutTheSignature(CapturedOutput output) {
        Source source = hmacSource("slug-that-stays-out", DedupeMode.NONE);
        String forged = "f".repeat(64);

        send("slug-that-stays-out", request(BODY, new Header("X-Signature", forged)));

        assertThat(output.getOut())
                .contains(
                        "A webhook was rejected (source id %s): The signature in the X-Signature"
                                        .formatted(source.getId())
                                + " header does not match")
                .doesNotContain(forged)
                .doesNotContain(SECRET)
                .doesNotContain("order.paid");
    }

    /** The slug is the address of the source's webhooks: whoever has it can send some. */
    @Test
    void rejectionIsLoggedWithTheIdOfTheSourceAndNotWithItsSlug(CapturedOutput output) {
        Source source = hmacSource("slug-that-stays-out", DedupeMode.NONE);

        send("slug-that-stays-out", request(BODY));
        send("slug-that-stays-out", request(BODY, new Header("X-Signature", "f".repeat(64))));

        assertThat(output.getOut())
                .contains("A webhook was rejected (source id %s): ".formatted(source.getId()))
                .doesNotContain("slug-that-stays-out");
    }

    /** Sends a request to the source with this slug, the way the HTTP endpoint does. */
    private IngestResult send(String slug, ReceivedRequest request) {
        return ingest.ingest(ingest.findSource(slug).orElseThrow(), request);
    }

    private Source hmacSource(String slug, DedupeMode dedupeMode) {
        return data.source(
                slug,
                "Source " + slug,
                "hmac",
                data.json("{\"header\": \"X-Signature\"}"),
                cipher.encrypt(SECRET),
                dedupeMode,
                null,
                true);
    }

    private Source sourceWith(String slug, DedupeMode dedupeMode, String dedupeHeader) {
        return data.source(
                slug,
                "Source " + slug,
                "none",
                data.json("{}"),
                null,
                dedupeMode,
                dedupeHeader,
                true);
    }

    private static ReceivedRequest request(byte[] body, Header... headers) {
        return new ReceivedRequest(
                "POST", "/in/orders", null, List.of(headers), body, "application/json");
    }

    private static String sign(byte[] body) {
        return HexFormat.of()
                .formatHex(
                        Hmac.compute(
                                Hmac.Algorithm.SHA256,
                                SECRET.getBytes(StandardCharsets.UTF_8),
                                body));
    }

    private static UUID accepted(IngestResult result) {
        assertThat(result).isInstanceOf(IngestResult.Accepted.class);
        return ((IngestResult.Accepted) result).eventId();
    }

    private long countEvents(Source source) {
        return jdbc.sql("SELECT count(*) FROM events WHERE source_id = ?")
                .param(source.getId())
                .query(Long.class)
                .single();
    }

    private double received(Source source, String result) {
        Counter counter =
                meters.find("postfly.events.received")
                        .tags("source", source.getId().toString(), "result", result)
                        .counter();
        return counter == null ? 0 : counter.count();
    }
}
