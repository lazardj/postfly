package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.Fixtures;
import org.postfly.common.Header;
import tools.jackson.databind.json.JsonMapper;

/**
 * Neither expected signature comes from the code under test.
 *
 * <ul>
 *   <li>The "docs" values are the ones GitHub publishes for testing an implementation, in
 *       "Validating webhook deliveries".
 *   <li>The ping fixture is a ping event in the format GitHub sends. Its signature was made with
 *       OpenSSL: {@code openssl dgst -sha256 -hmac "$SECRET" < ping.json}.
 * </ul>
 */
class GitHubVerifierTests {

    private static final byte[] DOCS_SECRET = utf8("It's a Secret to Everybody");
    private static final byte[] DOCS_BODY = utf8("Hello, World!");
    private static final String DOCS_SIGNATURE =
            "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17";

    private static final byte[] PING_SECRET = utf8("postfly-github-fixture-secret");
    private static final byte[] PING_BODY = Fixtures.bytes("github/ping.json");
    private static final String PING_SIGNATURE_HEX =
            "65fa9538aa0ed9b9db12ea5e545d021ce05f04c452d002603b86c060488ebb02";
    private static final String PING_SIGNATURE = "sha256=" + PING_SIGNATURE_HEX;
    private static final String PING_SHA1_SIGNATURE =
            "sha1=ecefde44ec9a22a777059239f736ce5fddc41510";
    private static final String PING_DELIVERY = "72d3162e-cc78-11e3-81ab-4c9367dc0958";

    private final GitHubVerifier verifier = new GitHubVerifier();

    @Test
    void isNamedGithub() {
        assertThat(verifier.name()).isEqualTo("github");
    }

    @Test
    void acceptsTheExampleFromGitHubsDocumentation() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(new Header("X-Hub-Signature-256", DOCS_SIGNATURE)), DOCS_BODY);

        VerificationResult result = verifier.verify(request, DOCS_SECRET, null);

        assertThat(result.outcome()).isEqualTo(VerificationResult.Outcome.VERIFIED);
        assertThat(result.reason()).isNull();
    }

    @Test
    void acceptsAPingDelivery() {
        assertThat(verify(pingDelivery(), PING_SECRET).isVerified()).isTrue();
    }

    @Test
    void rejectsABodyThatWasChanged() {
        byte[] tampered = PING_BODY.clone();
        // "private":false becomes "private":talse: one byte differs.
        int index = new String(tampered, StandardCharsets.ISO_8859_1).indexOf("false");
        tampered[index] = 't';

        VerificationResult result =
                verifier.verify(new WebhookRequest(pingHeaders(), tampered), PING_SECRET, null);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("X-Hub-Signature-256").contains("does not match");
    }

    /** What happens when something parses the JSON and writes it out again before verifying. */
    @Test
    void rejectsABodyThatGotANewlineAtTheEnd() {
        byte[] withNewline = new byte[PING_BODY.length + 1];
        System.arraycopy(PING_BODY, 0, withNewline, 0, PING_BODY.length);
        withNewline[PING_BODY.length] = '\n';

        assertThat(verify(new WebhookRequest(pingHeaders(), withNewline), PING_SECRET).accepted())
                .isFalse();
    }

    @Test
    void rejectsASignatureMadeWithAnotherSecret() {
        assertThat(verify(pingDelivery(), utf8("another-secret")).accepted()).isFalse();
    }

    @Test
    void rejectsADeliveryWithoutASignature() {
        WebhookRequest request = new WebhookRequest(pingHeadersWithout(), PING_BODY);

        VerificationResult result = verify(request, PING_SECRET);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).contains("X-Hub-Signature-256 header is missing");
    }

    /** GitHub still sends the SHA-1 header for old integrations. It is not enough. */
    @Test
    void rejectsADeliveryThatOnlyHasTheSha1Signature() {
        WebhookRequest request =
                new WebhookRequest(
                        pingHeadersWithout(new Header("X-Hub-Signature", PING_SHA1_SIGNATURE)),
                        PING_BODY);

        assertThat(verify(request, PING_SECRET).accepted()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "sha256=",
                // No prefix.
                PING_SIGNATURE_HEX,
                // The right digits under another prefix.
                "sha1=" + PING_SIGNATURE_HEX,
                "SHA256=" + PING_SIGNATURE_HEX,
                "sha256:" + PING_SIGNATURE_HEX,
                "sha256=not-hex",
                // The first half of the signature.
                "sha256=65fa9538aa0ed9b9db12ea5e545d021c",
                // One digit short.
                "sha256=65fa9538aa0ed9b9db12ea5e545d021ce05f04c452d002603b86c060488ebb0",
                // One byte more.
                PING_SIGNATURE + "00",
                PING_SIGNATURE + ",sha256=00",
            })
    void rejectsASignatureThatIsNotWellFormed(String value) {
        WebhookRequest request =
                new WebhookRequest(
                        pingHeadersWithout(new Header("X-Hub-Signature-256", value)), PING_BODY);

        assertThat(verify(request, PING_SECRET).accepted()).isFalse();
    }

    @Test
    void findsTheSignatureHeaderInAnyCase() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(new Header("x-hub-signature-256", PING_SIGNATURE)), PING_BODY);

        assertThat(verify(request, PING_SECRET).isVerified()).isTrue();
    }

    @Test
    void acceptsUppercaseHexAndSpaceAroundTheValue() {
        String value = " sha256=" + PING_SIGNATURE_HEX.toUpperCase(Locale.ROOT) + " ";
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Hub-Signature-256", value)), PING_BODY);

        assertThat(verify(request, PING_SECRET).isVerified()).isTrue();
    }

    @Test
    void acceptsWhenOneOfSeveralSignatureHeadersMatches() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(
                                new Header("X-Hub-Signature-256", "sha256=00"),
                                new Header("X-Hub-Signature-256", PING_SIGNATURE)),
                        PING_BODY);

        assertThat(verify(request, PING_SECRET).isVerified()).isTrue();
    }

    /** Without a secret nothing can be checked, so nothing is accepted: signed or not. */
    @ParameterizedTest
    @NullAndEmptySource
    void rejectsEverythingWhenTheSourceHasNoSecret(byte[] secret) {
        assertThat(verify(pingDelivery(), secret).accepted()).isFalse();
        assertThat(verify(new WebhookRequest(pingHeadersWithout(), PING_BODY), secret).accepted())
                .isFalse();
        assertThat(verify(pingDelivery(), secret).reason()).contains("no signing secret");
    }

    @Test
    void hasNoOptionsAndIgnoresTheConfig() {
        JsonMapper json = JsonMapper.shared();

        assertThat(verifier.verify(pingDelivery(), PING_SECRET, null).isVerified()).isTrue();
        assertThat(verifier.verify(pingDelivery(), PING_SECRET, json.readTree("{}")).isVerified())
                .isTrue();
        assertThat(
                        verifier.verify(
                                        pingDelivery(),
                                        PING_SECRET,
                                        json.readTree("{\"header\": \"X-Other\"}"))
                                .isVerified())
                .isTrue();
    }

    @Test
    void reasonForARejectionNamesNoSignature() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(new Header("X-Hub-Signature-256", "sha256=c0ffee")), PING_BODY);

        String reason = verify(request, PING_SECRET).reason();

        assertThat(reason).doesNotContain("c0ffee", PING_SIGNATURE_HEX);
    }

    @Test
    void deliveryIdIsTheProviderEventId() {
        assertThat(verifier.providerEventId(pingDelivery())).contains(PING_DELIVERY);
    }

    @Test
    void findsTheDeliveryIdInAnyCase() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(new Header("x-github-delivery", " " + PING_DELIVERY + " ")),
                        PING_BODY);

        assertThat(verifier.providerEventId(request)).contains(PING_DELIVERY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void emptyDeliveryIdIsNoProviderEventId(String value) {
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-GitHub-Delivery", value)), PING_BODY);

        assertThat(verifier.providerEventId(request)).isEmpty();
    }

    @Test
    void requestWithoutADeliveryIdHasNoProviderEventId() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(new Header("X-Hub-Signature-256", PING_SIGNATURE)), PING_BODY);

        assertThat(verifier.providerEventId(request)).isEmpty();
    }

    /** The fixture must stay as it is. This fails with a clear message if an editor changed it. */
    @Test
    void pingFixtureIsUnchanged() {
        assertThat(PING_BODY).hasSize(1127);
        assertThat(PING_BODY[PING_BODY.length - 1]).isEqualTo((byte) '}');
        assertThat(
                        HexFormat.of()
                                .formatHex(
                                        Hmac.compute(Hmac.Algorithm.SHA1, PING_SECRET, PING_BODY)))
                .as("the SHA-1 signature in this test is a real one")
                .isEqualTo(PING_SHA1_SIGNATURE.substring("sha1=".length()));
    }

    private VerificationResult verify(WebhookRequest request, byte[] secret) {
        return verifier.verify(request, secret, null);
    }

    /**
     * Both: GitHub still sends the older header, signed with the same secret, although this
     * verifier does not go by it.
     */
    @Test
    void namesBothHeadersOfGitHubAsThoseThatCarryASignature() {
        assertThat(verifier.signatureHeaders(JsonMapper.shared().readTree("{}")))
                .containsExactlyInAnyOrder("X-Hub-Signature-256", "X-Hub-Signature");
        assertThat(verifier.signatureHeaders(null))
                .containsExactlyInAnyOrder("X-Hub-Signature-256", "X-Hub-Signature");
    }

    private static WebhookRequest pingDelivery() {
        return new WebhookRequest(pingHeaders(), PING_BODY);
    }

    /** The headers of a delivery, as GitHub's documentation lists them. */
    private static List<Header> pingHeaders() {
        return pingHeadersWithout(new Header("X-Hub-Signature-256", PING_SIGNATURE));
    }

    /** The headers of the delivery with the given headers in place of the signature header. */
    private static List<Header> pingHeadersWithout(Header... instead) {
        List<Header> headers = new ArrayList<>();
        headers.add(new Header("Host", "postfly.example.com"));
        headers.add(new Header("User-Agent", "GitHub-Hookshot/044aadd"));
        headers.add(new Header("Content-Type", "application/json"));
        headers.add(new Header("X-GitHub-Delivery", PING_DELIVERY));
        headers.add(new Header("X-GitHub-Event", "ping"));
        headers.add(new Header("X-GitHub-Hook-ID", "292430182"));
        headers.add(new Header("X-GitHub-Hook-Installation-Target-ID", "1296269"));
        headers.add(new Header("X-GitHub-Hook-Installation-Target-Type", "repository"));
        headers.addAll(List.of(instead));
        return headers;
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
