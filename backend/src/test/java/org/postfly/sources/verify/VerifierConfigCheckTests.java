package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The check of the options that a source is saved with ({@link SignatureVerifier#checkConfig}), for
 * each verifier. It is stricter than {@link SignatureVerifier#verify}, which makes do with what it
 * finds.
 */
class VerifierConfigCheckTests {

    private static final String HMAC_OPTIONS =
            "The hmac verifier has these options and no others: header, algorithm, encoding,"
                    + " prefix.";
    private static final String STRIPE_OPTIONS =
            "The stripe verifier has these options and no others: toleranceSeconds.";
    private static final String HMAC_CANNOT = "The hmac verifier cannot use these options: ";
    private static final String HEADER_NAME =
            HMAC_CANNOT + "\"header\" must be the name of an HTTP header, such as X-Signature.";
    private static final String PREFIX =
            HMAC_CANNOT
                    + "\"prefix\" can have up to 100 characters, and no line breaks or other"
                    + " control characters.";
    private static final String TOLERANCE =
            "The stripe verifier cannot use these options: \"toleranceSeconds\" must be a whole"
                    + " number of at least 1.";

    private static final JsonMapper JSON = JsonMapper.shared();

    private final HmacVerifier hmac = new HmacVerifier();
    private final StripeVerifier stripe = new StripeVerifier(Clock.systemUTC());
    private final GitHubVerifier github = new GitHubVerifier();
    private final NoneVerifier none = new NoneVerifier();

    // A verifier without options

    @Test
    void verifierWithoutOptionsTakesAnEmptyObject() {
        for (SignatureVerifier verifier : List.of(github, none)) {
            assertThatCode(() -> verifier.checkConfig(json("{}"))).doesNotThrowAnyException();
            assertThatCode(() -> verifier.checkConfig(null)).doesNotThrowAnyException();
            assertThatCode(() -> verifier.checkConfig(json("null"))).doesNotThrowAnyException();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"{\"header\": \"X-Other\"}", "{\"toleranceSeconds\": 300}", "{\"\": 1}"})
    void verifierWithoutOptionsRefusesEveryOption(String config) {
        assertRefused(github, config, "The github verifier has no options.");
        assertRefused(none, config, "The none verifier has no options.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{}]", "\"{}\"", "5", "true"})
    void optionsThatAreNoObjectAreRefusedByEveryVerifier(String config) {
        for (SignatureVerifier verifier : List.of(github, none, hmac, stripe)) {
            assertRefused(
                    verifier,
                    config,
                    "The options of the %s verifier must be a JSON object."
                            .formatted(verifier.name()));
        }
    }

    // hmac

    static Stream<String> hmacOptionsThatCanBeUsed() {
        return Stream.of(
                "{\"header\": \"X-Signature\"}",
                "{\"header\": \"x\"}",
                "{\"header\": \"X-Hub-Signature-256\", \"algorithm\": \"sha256\","
                        + " \"encoding\": \"hex\", \"prefix\": \"sha256=\"}",
                "{\"header\": \"X-S\", \"algorithm\": \"sha1\"}",
                "{\"header\": \"X-S\", \"algorithm\": \"SHA512\", \"encoding\": \"BASE64\"}",
                "{\"header\": \"X-S\", \"algorithm\": null, \"encoding\": null, \"prefix\": null}",
                "{\"header\": \"X-S\", \"prefix\": \"\"}",
                "{\"header\": \"X-S\", \"prefix\": \"v1 = \"}",
                "{\"header\": \"%s\"}".formatted("h".repeat(Header.NAME_MAX)),
                "{\"header\": \"X-S\", \"prefix\": \"%s\"}".formatted("p".repeat(100)));
    }

    @ParameterizedTest
    @MethodSource("hmacOptionsThatCanBeUsed")
    void hmacTakesOptionsThatCanBeUsed(String config) {
        assertThatCode(() -> hmac.checkConfig(json(config))).doesNotThrowAnyException();
    }

    /** Otherwise a source could be saved that rejects every webhook for its options. */
    @ParameterizedTest
    @MethodSource("hmacOptionsThatCanBeUsed")
    void whatTheCheckOfHmacTakesIsNotWronglyConfiguredWhenAWebhookComes(String config) {
        WebhookRequest request = new WebhookRequest(List.of(), new byte[0]);

        VerificationResult result = hmac.verify(request, new byte[] {1}, json(config));

        assertThat(result.reason()).doesNotContain("not configured correctly");
    }

    static Stream<Arguments> hmacOptionsThatCannotBeUsed() {
        return Stream.of(
                Arguments.of("{}", HMAC_CANNOT + "\"header\" is required."),
                Arguments.of("{\"header\": null}", HMAC_CANNOT + "\"header\" is required."),
                Arguments.of("{\"header\": \"\"}", HMAC_CANNOT + "\"header\" is required."),
                Arguments.of("{\"header\": \"  \"}", HMAC_CANNOT + "\"header\" is required."),
                Arguments.of("{\"header\": 5}", HMAC_CANNOT + "\"header\" must be a string."),
                Arguments.of(
                        "{\"header\": [\"X-S\"]}", HMAC_CANNOT + "\"header\" must be a string."),
                Arguments.of("{\"header\": \" X-S\"}", HEADER_NAME),
                Arguments.of("{\"header\": \"X-S \"}", HEADER_NAME),
                Arguments.of("{\"header\": \"X S\"}", HEADER_NAME),
                Arguments.of("{\"header\": \"X-S:\"}", HEADER_NAME),
                Arguments.of("{\"header\": \"X-S\\r\\nX-Other: 1\"}", HEADER_NAME),
                Arguments.of("{\"header\": \"Überschrift\"}", HEADER_NAME),
                Arguments.of(
                        "{\"header\": \"%s\"}".formatted("h".repeat(Header.NAME_MAX + 1)),
                        HEADER_NAME),
                Arguments.of(
                        "{\"header\": \"X-S\", \"algorithm\": \"md5\"}",
                        HMAC_CANNOT + "\"algorithm\" must be one of: sha1, sha256, sha512."),
                Arguments.of(
                        "{\"header\": \"X-S\", \"algorithm\": \"\"}",
                        HMAC_CANNOT + "\"algorithm\" must be one of: sha1, sha256, sha512."),
                Arguments.of(
                        "{\"header\": \"X-S\", \"algorithm\": 256}",
                        HMAC_CANNOT + "\"algorithm\" must be a string."),
                Arguments.of(
                        "{\"header\": \"X-S\", \"encoding\": \"base32\"}",
                        HMAC_CANNOT + "\"encoding\" must be one of: hex, base64."),
                Arguments.of(
                        "{\"header\": \"X-S\", \"encoding\": true}",
                        HMAC_CANNOT + "\"encoding\" must be a string."),
                Arguments.of(
                        "{\"header\": \"X-S\", \"prefix\": 1}",
                        HMAC_CANNOT + "\"prefix\" must be a string."),
                Arguments.of(
                        "{\"header\": \"X-S\", \"prefix\": \"%s\"}".formatted("p".repeat(101)),
                        PREFIX),
                Arguments.of("{\"header\": \"X-S\", \"prefix\": \"a\\nb\"}", PREFIX),
                Arguments.of("{\"header\": \"X-S\", \"prefix\": \"a\\u0000\"}", PREFIX),
                Arguments.of("{\"header\": \"X-S\", \"Header\": \"X-T\"}", HMAC_OPTIONS),
                Arguments.of("{\"header\": \"X-S\", \"toleranceSeconds\": 300}", HMAC_OPTIONS),
                Arguments.of("{\"header\": \"X-S\", \"algoritm\": \"sha1\"}", HMAC_OPTIONS),
                Arguments.of("{\"headers\": \"X-S\"}", HMAC_OPTIONS));
    }

    @ParameterizedTest
    @MethodSource("hmacOptionsThatCannotBeUsed")
    void hmacRefusesOptionsThatCannotBeUsed(String config, String message) {
        assertRefused(hmac, config, message);
    }

    @Test
    void hmacRefusesNoOptionsAtAll() {
        assertThatThrownBy(() -> hmac.checkConfig(null))
                .isInstanceOf(InvalidVerifierConfigException.class)
                .hasMessage(HMAC_CANNOT + "\"header\" is required.");
    }

    /** The message is shown to whoever sets the options, and a value can be anything. */
    @Test
    void messageOfARefusalNeverRepeatsAValue() {
        String[] configs = {
            "{\"header\": \"X-S\", \"algorithm\": \"VALUE-OF-MINE\"}",
            "{\"header\": \"X-S\", \"encoding\": \"VALUE-OF-MINE\"}",
            "{\"header\": \"VALUE OF MINE\"}",
            "{\"header\": \"X-S\", \"prefix\": \"VALUE-OF-MINE\\n\"}",
            "{\"header\": \"X-S\", \"VALUE-OF-MINE\": 1}",
        };
        for (String config : configs) {
            assertThatThrownBy(() -> hmac.checkConfig(json(config)))
                    .isInstanceOf(InvalidVerifierConfigException.class)
                    .message()
                    .doesNotContainIgnoringCase("VALUE");
        }
        assertThatThrownBy(() -> stripe.checkConfig(json("{\"toleranceSeconds\": \"VALUE\"}")))
                .message()
                .doesNotContain("VALUE");
        assertThatThrownBy(() -> github.checkConfig(json("{\"VALUE\": \"VALUE\"}")))
                .message()
                .doesNotContain("VALUE");
    }

    // stripe

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"toleranceSeconds\": 1}",
                "{\"toleranceSeconds\": 300}",
                "{\"toleranceSeconds\": 86400}",
                "{\"toleranceSeconds\": null}",
            })
    void stripeTakesOptionsThatCanBeUsed(String config) {
        assertThatCode(() -> stripe.checkConfig(json(config))).doesNotThrowAnyException();
        assertThatCode(() -> stripe.checkConfig(null)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "\"300\"", "true", "[300]", "1e30", "{}"})
    void stripeRefusesAToleranceThatIsNotAPositiveWholeNumber(String tolerance) {
        assertRefused(stripe, "{\"toleranceSeconds\": %s}".formatted(tolerance), TOLERANCE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"tolerance\": 300}",
                "{\"toleranceseconds\": 300}",
                "{\"toleranceSeconds\": 300, \"header\": \"Stripe-Signature\"}",
            })
    void stripeRefusesAnOptionThatItDoesNotHave(String config) {
        assertRefused(stripe, config, STRIPE_OPTIONS);
    }

    private static void assertRefused(SignatureVerifier verifier, String config, String message) {
        assertThatThrownBy(() -> verifier.checkConfig(json(config)))
                .isInstanceOf(InvalidVerifierConfigException.class)
                .hasMessage(message);
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }
}
