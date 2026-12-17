package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.Fixtures;
import org.postfly.common.Header;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fixture is an event in the format Stripe sends. Its signatures do not come from the code
 * under test. They were made with OpenSSL, following the steps in Stripe's documentation:
 *
 * <pre>{@code
 * { printf '%s.' "$TIMESTAMP"; cat payment_intent.succeeded.json; } \
 *     | openssl dgst -sha256 -hmac "$SECRET"
 * }</pre>
 */
class StripeVerifierTests {

    private static final byte[] SECRET = utf8("whsec_postfly_fixture_secret");
    private static final byte[] PREVIOUS_SECRET = utf8("whsec_postfly_previous_secret");
    private static final byte[] BODY = Fixtures.bytes("stripe/payment_intent.succeeded.json");

    /** 2026-03-02T09:15:42Z. */
    private static final long TIMESTAMP = 1772442942L;

    private static final String SIGNATURE =
            "42df7212ceacf624caf5e6dc443caa8d6f14d60dc79ec9367c603f5162655bfe";
    private static final String PREVIOUS_SECRET_SIGNATURE =
            "03a1e55ed0b762633e5f3e3fb219c25aabafaef9bd1a3d006ba419e10df6170f";
    private static final String HEADER = "t=" + TIMESTAMP + ",v1=" + SIGNATURE;
    private static final String EVENT_ID = "evt_1PostflyFixture0000000001";

    private final JsonMapper json = JsonMapper.shared();

    @Test
    void isNamedStripe() {
        assertThat(verifierAt(TIMESTAMP).name()).isEqualTo("stripe");
    }

    @Test
    void acceptsAnEventSentAMomentAgo() {
        VerificationResult result = verify(TIMESTAMP + 2, HEADER);

        assertThat(result.outcome()).isEqualTo(VerificationResult.Outcome.VERIFIED);
        assertThat(result.reason()).isNull();
    }

    /** The header as Stripe sends it in a sandbox: with a v0 entry that must be ignored. */
    @Test
    void acceptsAHeaderWithAV0Entry() {
        String header =
                HEADER + ",v0=6ffbb59b2300aae63f272406069a9788598b792a944a07aba816edb039989a39";

        assertThat(verify(TIMESTAMP + 2, header).isVerified()).isTrue();
    }

    @Test
    void ignoresEntriesItDoesNotKnow() {
        String header = "destination=we_123," + HEADER + ",payload=a25aefc6,flag";

        assertThat(verify(TIMESTAMP + 2, header).isVerified()).isTrue();
    }

    @Test
    void rejectsABodyThatWasChanged() {
        byte[] tampered =
                new String(BODY, StandardCharsets.UTF_8)
                        .replace("\"amount\": 2000", "\"amount\": 2")
                        .getBytes(StandardCharsets.UTF_8);
        assertThat(tampered).isNotEqualTo(BODY);

        VerificationResult result =
                verifierAt(TIMESTAMP + 2).verify(request(tampered, HEADER), SECRET, null);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("No v1 signature").contains("matches");
    }

    /** What happens when something parses the JSON and writes it out again before verifying. */
    @Test
    void rejectsABodyThatWasWrittenOutAgain() {
        byte[] compact = utf8(json.readTree(BODY).toString());

        assertThat(
                        verifierAt(TIMESTAMP + 2)
                                .verify(request(compact, HEADER), SECRET, null)
                                .accepted())
                .isFalse();
    }

    @Test
    void rejectsASignatureMadeWithAnotherSecret() {
        VerificationResult result =
                verifierAt(TIMESTAMP + 2)
                        .verify(request(BODY, HEADER), utf8("whsec_another_secret"), null);

        assertThat(result.accepted()).isFalse();
    }

    /** The signature covers the timestamp, so an old webhook cannot be given a new one. */
    @Test
    void rejectsAHeaderWhoseTimestampWasChanged() {
        long later = TIMESTAMP + 86_400;
        String header = "t=" + later + ",v1=" + SIGNATURE;

        assertThat(verify(later, header).accepted()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 299, 300})
    void acceptsAnEventUpToTheDefaultToleranceOld(long age) {
        assertThat(verify(TIMESTAMP + age, HEADER).isVerified()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {301, 3600, 86_400 * 365})
    void rejectsAnEventOlderThanTheDefaultTolerance(long age) {
        VerificationResult result = verify(TIMESTAMP + age, HEADER);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("older than the tolerance of 300 seconds");
    }

    /** The server's clock may be a little behind Stripe's. */
    @ParameterizedTest
    @ValueSource(longs = {1, 300})
    void acceptsATimestampSlightlyInTheFuture(long ahead) {
        assertThat(verify(TIMESTAMP - ahead, HEADER).isVerified()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {301, 86_400})
    void rejectsATimestampFarInTheFuture(long ahead) {
        VerificationResult result = verify(TIMESTAMP - ahead, HEADER);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("in the future").contains("300 seconds");
    }

    @ParameterizedTest
    @CsvSource({"60, 60, true", "60, 61, false", "86400, 86400, true", "1, 1, true", "1, 2, false"})
    void toleranceCanBeSetOnTheSource(long tolerance, long age, boolean accepted) {
        JsonNode config = json.readTree("{\"toleranceSeconds\": %d}".formatted(tolerance));

        VerificationResult result =
                verifierAt(TIMESTAMP + age).verify(request(BODY, HEADER), SECRET, config);

        assertThat(result.accepted()).isEqualTo(accepted);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"toleranceSeconds\": null}",
                "{\"somethingElse\": 1}",
            })
    void toleranceIs300SecondsWhenItIsNotSet(String config) {
        JsonNode options = json.readTree(config);

        assertThat(
                        verifierAt(TIMESTAMP + 300)
                                .verify(request(BODY, HEADER), SECRET, options)
                                .accepted())
                .isTrue();
        assertThat(
                        verifierAt(TIMESTAMP + 301)
                                .verify(request(BODY, HEADER), SECRET, options)
                                .accepted())
                .isFalse();
    }

    /**
     * Stripe's documentation warns against a tolerance of zero, and there is no way to turn the
     * check off.
     */
    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "\"300\"", "true", "[300]", "1e30"})
    void rejectsEverythingWhenTheToleranceIsNotAPositiveWholeNumber(String tolerance) {
        JsonNode config = json.readTree("{\"toleranceSeconds\": %s}".formatted(tolerance));

        VerificationResult result =
                verifierAt(TIMESTAMP).verify(request(BODY, HEADER), SECRET, config);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason())
                .contains("not configured correctly")
                .contains("toleranceSeconds");
    }

    /** While a signing secret is replaced, Stripe signs with the old and the new one. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "t=1772442942,v1=" + PREVIOUS_SECRET_SIGNATURE + ",v1=" + SIGNATURE,
                "t=1772442942,v1=" + SIGNATURE + ",v1=" + PREVIOUS_SECRET_SIGNATURE,
                "v1=" + PREVIOUS_SECRET_SIGNATURE + ",v1=" + SIGNATURE + ",t=1772442942",
            })
    void acceptsWhenOneOfSeveralSignaturesMatches(String header) {
        assertThat(verifierAt(TIMESTAMP).verify(request(BODY, header), SECRET, null).isVerified())
                .isTrue();
        assertThat(
                        verifierAt(TIMESTAMP)
                                .verify(request(BODY, header), PREVIOUS_SECRET, null)
                                .isVerified())
                .isTrue();
    }

    @Test
    void rejectsARequestWithoutTheSignatureHeader() {
        VerificationResult result =
                verifierAt(TIMESTAMP)
                        .verify(
                                new WebhookRequest(
                                        List.of(new Header("Content-Type", "application/json")),
                                        BODY),
                                SECRET,
                                null);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("Stripe-Signature header is missing");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                ",",
                "t=",
                "t=1772442942",
                "v1=" + SIGNATURE,
                "t=,v1=" + SIGNATURE,
                "t=soon,v1=" + SIGNATURE,
                "t=-1772442942,v1=" + SIGNATURE,
                "t=+1772442942,v1=" + SIGNATURE,
                "t=1772442942.0,v1=" + SIGNATURE,
                // Too long to be a timestamp.
                "t=99999999999999999999999999,v1=" + SIGNATURE,
                // Two timestamps, even equal ones.
                "t=1772442942,t=1772442942,v1=" + SIGNATURE,
                "t=1772442942,v1=" + SIGNATURE + ",t=1",
                // The right digits under another scheme.
                "t=1772442942,v0=" + SIGNATURE,
                "t=1772442942,v2=" + SIGNATURE,
                "t=1772442942,V1=" + SIGNATURE,
                "t=1772442942,v1=",
                "t=1772442942,v1=not-hex",
                // The first half of the signature.
                "t=1772442942,v1=42df7212ceacf624caf5e6dc443caa8d",
                "t=1772442942,v1=" + SIGNATURE + "00",
                // Other separators.
                "t=1772442942;v1=" + SIGNATURE,
                "t=1772442942 v1=" + SIGNATURE,
                "t:1772442942,v1:" + SIGNATURE,
                "1772442942," + SIGNATURE,
            })
    void rejectsAHeaderThatIsNotWellFormed(String header) {
        assertThat(verify(TIMESTAMP, header).accepted()).isFalse();
    }

    /** The same number written another way is another text, and the text is what was signed. */
    @Test
    void rejectsATimestampWrittenDifferently() {
        assertThat(verify(TIMESTAMP, "t=01772442942,v1=" + SIGNATURE).accepted()).isFalse();
    }

    @Test
    void acceptsSpacesAroundTheEntriesAndUppercaseHex() {
        String header = " t=1772442942 , v1=" + SIGNATURE.toUpperCase(Locale.ROOT) + " ";

        assertThat(verify(TIMESTAMP, header).isVerified()).isTrue();
    }

    @Test
    void findsTheHeaderInAnyCase() {
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("stripe-signature", HEADER)), BODY);

        assertThat(verifierAt(TIMESTAMP).verify(request, SECRET, null).isVerified()).isTrue();
    }

    @Test
    void acceptsWhenOneOfSeveralHeadersIsValid() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(
                                new Header("Stripe-Signature", "t=1772442942,v1=00"),
                                new Header("Stripe-Signature", HEADER)),
                        BODY);

        assertThat(verifierAt(TIMESTAMP).verify(request, SECRET, null).isVerified()).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    void rejectsEverythingWhenTheSourceHasNoSecret(byte[] secret) {
        VerificationResult result =
                verifierAt(TIMESTAMP).verify(request(BODY, HEADER), secret, null);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("no signing secret");
    }

    @Test
    void reasonForARejectionNamesNoSignature() {
        String reason = verify(TIMESTAMP, "t=1772442942,v1=c0ffee").reason();

        assertThat(reason).doesNotContain("c0ffee", SIGNATURE, "1772442942");
    }

    @Test
    void eventIdIsTheProviderEventId() {
        assertThat(verifierAt(TIMESTAMP).providerEventId(request(BODY, HEADER))).contains(EVENT_ID);
    }

    /** The object inside an event has an id of its own. It is not the event's. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"data\":{\"object\":{\"id\":\"pi_1\"}},\"id\":\"evt_2\"} | evt_2",
                "{\"list\":[{\"id\":\"a\"},[{\"id\":\"b\"}]],\"n\":1,\"id\":\"evt_3\",\"x\":2} |"
                        + " evt_3",
                "{\"id\":\" evt_4 \"} | evt_4",
                "{\"id\":\"evt_5\",\"id\":\"evt_6\"} | evt_5",
                // Enough to find the id, although the rest is cut off.
                "{\"id\":\"evt_7\",\"data\":{ | evt_7",
            })
    void readsTheTopLevelId(String body, String expected) {
        assertThat(verifierAt(TIMESTAMP).providerEventId(request(utf8(body), HEADER)))
                .contains(expected);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "   ",
                "not json",
                "\"evt_1\"",
                "[{\"id\":\"evt_1\"}]",
                "{}",
                "{\"data\":{\"object\":{\"id\":\"pi_1\"}}}",
                "{\"id\":42}",
                "{\"id\":null}",
                "{\"id\":{\"id\":\"evt_1\"}}",
                "{\"id\":\"\"}",
                "{\"id\":\"  \"}",
                "{\"ID\":\"evt_1\"}",
                "{\"data\":{\"object\":",
                "id=evt_1&type=charge.succeeded",
            })
    void bodyWithoutATopLevelTextIdHasNoProviderEventId(String body) {
        assertThat(verifierAt(TIMESTAMP).providerEventId(request(utf8(body), HEADER))).isEmpty();
    }

    @Test
    void bodyNestedTooDeeplyToReadHasNoProviderEventId() {
        String body = "{\"a\":" + "[".repeat(5000) + "]".repeat(5000) + ",\"id\":\"evt_1\"}";

        assertThat(verifierAt(TIMESTAMP).providerEventId(request(utf8(body), HEADER))).isEmpty();
    }

    @Test
    void namesTheHeaderOfStripeAsTheOneThatCarriesTheSignature() {
        StripeVerifier verifier = verifierAt(TIMESTAMP);

        assertThat(verifier.signatureHeaders(json.readTree("{}")))
                .containsExactly("Stripe-Signature");
        assertThat(verifier.signatureHeaders(json.readTree("{\"toleranceSeconds\": 60}")))
                .containsExactly("Stripe-Signature");
        assertThat(verifier.signatureHeaders(null)).containsExactly("Stripe-Signature");
    }

    /** The fixture must stay as it is. This fails with a clear message if an editor changed it. */
    @Test
    void fixtureIsUnchanged() {
        assertThat(BODY).hasSize(756);
        assertThat(BODY[BODY.length - 1]).isEqualTo((byte) '}');
    }

    private VerificationResult verify(long nowEpochSecond, String header) {
        return verifierAt(nowEpochSecond).verify(request(BODY, header), SECRET, null);
    }

    private static StripeVerifier verifierAt(long epochSecond) {
        return new StripeVerifier(Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC));
    }

    private static WebhookRequest request(byte[] body, String signatureHeader) {
        return new WebhookRequest(
                List.of(
                        new Header("Content-Type", "application/json; charset=utf-8"),
                        new Header("User-Agent", "Stripe/1.0 (+https://stripe.com/docs/webhooks)"),
                        new Header("Stripe-Signature", signatureHeader)),
                body);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
