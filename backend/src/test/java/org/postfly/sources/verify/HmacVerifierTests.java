package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The expected signatures are the published test vectors for the key "Jefe" and the message "what
 * do ya want for nothing?" (RFC 2202 for SHA-1, RFC 4231 for SHA-256 and SHA-512), so they do not
 * depend on the code under test.
 */
class HmacVerifierTests {

    private static final byte[] SECRET = "Jefe".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BODY =
            "what do ya want for nothing?".getBytes(StandardCharsets.UTF_8);
    private static final String SHA1 = "effcdf6ae5eb2fa2d27416d5f184df9c259a7c79";
    private static final String SHA256 =
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843";
    private static final String SHA512 =
            "164b7a7bfcf819e2e395fbe73b56e0a387bd64222e831fd610270cd7ea250554"
                    + "9758bf75c05a994a6d034f65f8f0e6fdcaeab1a34d4a6b4b636e070a38bce737";

    private final HmacVerifier verifier = new HmacVerifier();
    private final JsonMapper json = JsonMapper.shared();

    @Test
    void isNamedHmac() {
        assertThat(verifier.name()).isEqualTo("hmac");
    }

    @Test
    void acceptsAHexSha256SignatureByDefault() {
        VerificationResult result = verify("{\"header\": \"X-Signature\"}", SHA256);

        assertThat(result.outcome()).isEqualTo(VerificationResult.Outcome.VERIFIED);
        assertThat(result.accepted()).isTrue();
        assertThat(result.isVerified()).isTrue();
        assertThat(result.reason()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"sha1," + SHA1, "sha256," + SHA256, "sha512," + SHA512, "SHA256," + SHA256})
    void acceptsEachAlgorithm(String algorithm, String signature) {
        String config = "{\"header\": \"X-Signature\", \"algorithm\": \"%s\"}".formatted(algorithm);

        assertThat(verify(config, signature).isVerified()).isTrue();
    }

    @Test
    void rejectsASignatureMadeWithAnotherAlgorithm() {
        String config = "{\"header\": \"X-Signature\", \"algorithm\": \"sha512\"}";

        assertThat(verify(config, SHA256).accepted()).isFalse();
    }

    @Test
    void acceptsUppercaseHex() {
        assertThat(verify("{\"header\": \"X-Signature\"}", SHA256.toUpperCase()).isVerified())
                .isTrue();
    }

    @Test
    void acceptsABase64Signature() {
        String base64 = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(SHA256));
        String config = "{\"header\": \"X-Signature\", \"encoding\": \"base64\"}";

        assertThat(verify(config, base64).isVerified()).isTrue();
        assertThat(verify(config, SHA256).accepted()).as("hex where base64 is expected").isFalse();
    }

    @Test
    void stripsTheConfiguredPrefix() {
        String config = "{\"header\": \"X-Hub-Signature-256\", \"prefix\": \"sha256=\"}";

        assertThat(verify(config, "X-Hub-Signature-256", "sha256=" + SHA256).isVerified()).isTrue();
        assertThat(verify(config, "X-Hub-Signature-256", SHA256).accepted())
                .as("the prefix is missing")
                .isFalse();
    }

    @Test
    void findsTheHeaderWithoutRegardToCase() {
        assertThat(verify("{\"header\": \"X-Signature\"}", "x-signature", SHA256).isVerified())
                .isTrue();
    }

    @Test
    void ignoresWhitespaceAroundTheSignature() {
        assertThat(verify("{\"header\": \"X-Signature\"}", "  " + SHA256 + " ").isVerified())
                .isTrue();
    }

    @Test
    void acceptsWhenAnyOfSeveralHeaderValuesMatches() {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(
                                new Header("X-Signature", "0".repeat(64)),
                                new Header("X-Signature", SHA256)),
                        BODY);

        assertThat(verifier.verify(request, SECRET, config("{\"header\": \"X-Signature\"}")))
                .extracting(VerificationResult::isVerified)
                .isEqualTo(true);
    }

    @Test
    void rejectsAWrongSignature() {
        String wrong = SHA256.substring(0, 63) + "4";

        VerificationResult result = verify("{\"header\": \"X-Signature\"}", wrong);

        assertThat(result.outcome()).isEqualTo(VerificationResult.Outcome.REJECTED);
        assertThat(result.accepted()).isFalse();
        assertThat(result.reason())
                .isEqualTo("The signature in the X-Signature header does not match")
                .doesNotContain(wrong);
    }

    @ParameterizedTest
    @ValueSource(strings = {"what do ya want for nothing?\n", "What do ya want for nothing?", ""})
    void rejectsAChangedBody(String body) {
        WebhookRequest request =
                new WebhookRequest(
                        List.of(new Header("X-Signature", SHA256)),
                        body.getBytes(StandardCharsets.UTF_8));

        assertThat(
                        verifier.verify(request, SECRET, config("{\"header\": \"X-Signature\"}"))
                                .accepted())
                .isFalse();
    }

    @Test
    void rejectsAWrongSecret() {
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Signature", SHA256)), BODY);
        byte[] wrongSecret = "jefe".getBytes(StandardCharsets.UTF_8);

        assertThat(
                        verifier.verify(
                                        request,
                                        wrongSecret,
                                        config("{\"header\": \"X-Signature\"}"))
                                .accepted())
                .isFalse();
    }

    @Test
    void rejectsAMissingHeader() {
        WebhookRequest request = new WebhookRequest(List.of(new Header("X-Other", SHA256)), BODY);

        VerificationResult result =
                verifier.verify(request, SECRET, config("{\"header\": \"X-Signature\"}"));

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason()).isEqualTo("The X-Signature header is missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-hex", "5bdc", "zz" + SHA256, SHA256 + "00"})
    void rejectsAMalformedSignature(String signature) {
        assertThat(verify("{\"header\": \"X-Signature\"}", signature).accepted()).isFalse();
    }

    @Test
    void rejectsEverythingWhenTheSourceHasNoSecret() {
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Signature", SHA256)), BODY);
        JsonNode config = config("{\"header\": \"X-Signature\"}");

        assertThat(verifier.verify(request, null, config).reason())
                .isEqualTo("The source has no signing secret");
        assertThat(verifier.verify(request, new byte[0], config).accepted()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{} | \"header\" is required",
                "{\"header\": \"  \"} | \"header\" is required",
                "{\"header\": 5} | \"header\" must be a string",
                "{\"header\": \"X-S\", \"algorithm\": \"md5\"} | \"algorithm\" must be one of:"
                        + " sha1, sha256, sha512",
                "{\"header\": \"X-S\", \"encoding\": \"base32\"} | \"encoding\" must be one of:"
                        + " hex, base64",
                "{\"header\": \"X-S\", \"prefix\": 1} | \"prefix\" must be a string"
            })
    void rejectsEverythingWhenTheOptionsAreWrong(String config, String problem) {
        VerificationResult result = verify(config, "X-S", SHA256);

        assertThat(result.accepted()).isFalse();
        assertThat(result.reason())
                .isEqualTo("The hmac verifier is not configured correctly: " + problem);
    }

    @Test
    void rejectsEverythingWhenThereAreNoOptionsAtAll() {
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Signature", SHA256)), BODY);

        assertThat(verifier.verify(request, SECRET, null).accepted()).isFalse();
    }

    @Test
    void signsTheExactBytesOfABodyThatIsNotText() {
        byte[] body = {0, (byte) 0xff, (byte) 0xfe, '\n'};
        String signature =
                HexFormat.of().formatHex(Hmac.compute(Hmac.Algorithm.SHA256, SECRET, body));
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Signature", signature)), body);

        assertThat(
                        verifier.verify(request, SECRET, config("{\"header\": \"X-Signature\"}"))
                                .isVerified())
                .isTrue();
    }

    @Test
    void hasNoProviderEventId() {
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Signature", SHA256)), BODY);

        assertThat(verifier.providerEventId(request)).isEmpty();
    }

    // The header that carries the signature

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "{\"header\": \"X-Signature\"} | X-Signature",
                "{\"header\": \"X-Shop-Hmac-Sha256\", \"encoding\": \"base64\"} |"
                        + " X-Shop-Hmac-Sha256",
                "{\"header\": \"x-signature\", \"prefix\": \"sha256=\"} | x-signature",
                "{\"header\": \" X-Signature \"} | X-Signature",
            })
    void namesTheHeaderOfItsOptionsAsTheOneThatCarriesTheSignature(String config, String header) {
        assertThat(verifier.signatureHeaders(config(config))).containsExactly(header);
    }

    /** The header that it names is the one that it verifies by. */
    @Test
    void verifiesByTheHeaderThatItNames() {
        JsonNode config = config("{\"header\": \"X-Shop-Signature\"}");
        String named = verifier.signatureHeaders(config).get(0);

        WebhookRequest request = new WebhookRequest(List.of(new Header(named, SHA256)), BODY);

        assertThat(verifier.verify(request, SECRET, config).isVerified()).isTrue();
    }

    /** Options that cannot be read name no header. No webhook is verified by them either. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "null",
                "{\"header\": \"\"}",
                "{\"header\": \"  \"}",
                "{\"header\": 5}",
                "{\"header\": null}",
                "{\"header\": \"X-Signature\", \"algorithm\": \"md5\"}",
                "{\"header\": \"X-Signature\", \"encoding\": 1}",
            })
    void namesNoHeaderWhenTheOptionsAreWrong(String config) {
        assertThat(verifier.signatureHeaders(config(config))).isEmpty();
    }

    @Test
    void namesNoHeaderWithoutOptions() {
        assertThat(verifier.signatureHeaders(null)).isEmpty();
    }

    private VerificationResult verify(String config, String signature) {
        return verify(config, "X-Signature", signature);
    }

    private VerificationResult verify(String config, String header, String signature) {
        WebhookRequest request = new WebhookRequest(List.of(new Header(header, signature)), BODY);
        return verifier.verify(request, SECRET, config(config));
    }

    private JsonNode config(String text) {
        return json.readTree(text);
    }
}
