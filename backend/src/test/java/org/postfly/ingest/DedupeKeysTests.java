package org.postfly.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.Source;
import org.postfly.sources.verify.SignatureVerifier;
import org.postfly.sources.verify.VerificationResult;
import org.postfly.sources.verify.WebhookRequest;
import tools.jackson.databind.JsonNode;

class DedupeKeysTests {

    /** SHA-256 of the three bytes "abc", from FIPS 180-2. */
    private static final String SHA256_OF_ABC =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private final SignatureVerifier withoutProviderIds = verifier(null);

    @Test
    void sourceThatDoesNotDeduplicateHasNoKey() {
        WebhookRequest request = request("abc", new Header("X-Request-Id", "req_1"));

        assertThat(DedupeKeys.compute(source(DedupeMode.NONE, null), verifier("evt_1"), request))
                .isNull();
    }

    @Test
    void bodyHashIsTheSha256OfTheExactBytes() {
        Source source = source(DedupeMode.BODY_HASH, null);

        assertThat(DedupeKeys.compute(source, withoutProviderIds, request("abc")))
                .isEqualTo(SHA256_OF_ABC);
        assertThat(DedupeKeys.compute(source, withoutProviderIds, request("abc\n")))
                .as("one more byte is another body")
                .isNotEqualTo(SHA256_OF_ABC);
    }

    @Test
    void bodyHashOfAnEmptyBodyIsStillAKey() {
        assertThat(
                        DedupeKeys.compute(
                                source(DedupeMode.BODY_HASH, null),
                                withoutProviderIds,
                                request("")))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    void headerModeUsesTheNamedHeader() {
        Source source = source(DedupeMode.HEADER, "X-Request-Id");

        assertThat(
                        DedupeKeys.compute(
                                source,
                                withoutProviderIds,
                                request("abc", new Header("x-request-id", "  req_1 "))))
                .isEqualTo("req_1");
    }

    @Test
    void headerModeHasNoKeyWhenTheHeaderIsMissingOrBlank() {
        Source source = source(DedupeMode.HEADER, "X-Request-Id");

        assertThat(DedupeKeys.compute(source, withoutProviderIds, request("abc"))).isNull();
        assertThat(
                        DedupeKeys.compute(
                                source,
                                withoutProviderIds,
                                request("abc", new Header("X-Request-Id", "   "))))
                .isNull();
    }

    @Test
    void headerModeHasNoKeyWhenNoHeaderIsConfigured() {
        assertThat(
                        DedupeKeys.compute(
                                source(DedupeMode.HEADER, null),
                                withoutProviderIds,
                                request("abc", new Header("X-Request-Id", "req_1"))))
                .isNull();
    }

    @Test
    void providerIdModeUsesTheVerifiersId() {
        assertThat(
                        DedupeKeys.compute(
                                source(DedupeMode.PROVIDER_ID, null),
                                verifier("evt_123"),
                                request("abc")))
                .isEqualTo("evt_123");
    }

    @Test
    void providerIdModeHasNoKeyWhenTheVerifierGivesNoId() {
        assertThat(
                        DedupeKeys.compute(
                                source(DedupeMode.PROVIDER_ID, null),
                                withoutProviderIds,
                                request("abc")))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 199, 200})
    void keyUpToTheLimitIsKeptAsItIs(int length) {
        String value = "k".repeat(length);

        assertThat(
                        DedupeKeys.compute(
                                source(DedupeMode.HEADER, "X-Request-Id"),
                                withoutProviderIds,
                                request("abc", new Header("X-Request-Id", value))))
                .isEqualTo(value);
    }

    @Test
    void longerKeyIsReplacedByItsHash() {
        Source source = source(DedupeMode.HEADER, "X-Request-Id");
        String value = "k".repeat(201);
        String other = "k".repeat(200) + "x";

        String key =
                DedupeKeys.compute(
                        source,
                        withoutProviderIds,
                        request("abc", new Header("X-Request-Id", value)));

        assertThat(key).startsWith("sha256:").hasSize("sha256:".length() + 64);
        assertThat(
                        DedupeKeys.compute(
                                source,
                                withoutProviderIds,
                                request("abc", new Header("X-Request-Id", value))))
                .as("the same long value gives the same key")
                .isEqualTo(key);
        assertThat(
                        DedupeKeys.compute(
                                source,
                                withoutProviderIds,
                                request("abc", new Header("X-Request-Id", other))))
                .isNotEqualTo(key);
    }

    private static WebhookRequest request(String body, Header... headers) {
        return new WebhookRequest(List.of(headers), body.getBytes(StandardCharsets.UTF_8));
    }

    private static Source source(DedupeMode mode, String dedupeHeader) {
        return new Source(
                UUID.randomUUID(),
                "orders",
                "Orders",
                "none",
                null,
                null,
                mode,
                dedupeHeader,
                true,
                Instant.EPOCH,
                Instant.EPOCH);
    }

    private static SignatureVerifier verifier(String providerEventId) {
        return new SignatureVerifier() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public VerificationResult verify(
                    WebhookRequest request, byte[] secret, JsonNode config) {
                return VerificationResult.verified();
            }

            @Override
            public Optional<String> providerEventId(WebhookRequest request) {
                return Optional.ofNullable(providerEventId);
            }
        };
    }
}
