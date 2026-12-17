package org.postfly.sources.verify;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies webhooks from Stripe.
 *
 * <p>Stripe sends {@code Stripe-Signature: t=<timestamp>,v1=<hex>}. The signature is the
 * HMAC-SHA256 of the timestamp, a dot and the request body, with the endpoint's signing secret
 * ({@code whsec_...}) as the key. A webhook is accepted when one {@code v1} signature matches and
 * the timestamp is no more than the tolerance away from the current time, in either direction. The
 * timestamp check is what stops a captured webhook from being sent again later.
 *
 * <ul>
 *   <li>The header has several {@code v1} entries while a signing secret is being replaced. One
 *       match is enough.
 *   <li>Every other entry, such as {@code v0}, is ignored.
 *   <li>Stripe signs each delivery attempt anew, so a retry has another timestamp and signature.
 *       What stays the same is the event's {@code id} in the body, which is the provider id that a
 *       source deduplicates by.
 * </ul>
 *
 * <p>Options, in the source's verifier config:
 *
 * <ul>
 *   <li>{@code toleranceSeconds}: how far the timestamp may be from the current time. A whole
 *       number of at least 1; 300 if it is not set.
 * </ul>
 *
 * @see <a href="https://docs.stripe.com/webhooks">Receive Stripe events in your webhook
 *     endpoint</a>
 */
@Component
class StripeVerifier implements SignatureVerifier {

    static final String SIGNATURE_HEADER = "Stripe-Signature";
    static final long DEFAULT_TOLERANCE_SECONDS = 300;

    private static final String TOLERANCE_OPTION = "toleranceSeconds";
    private static final byte[] DOT = {'.'};

    /** Seconds since 1970 have ten digits until the year 2286. More is not a timestamp. */
    private static final int MAX_TIMESTAMP_DIGITS = 12;

    private final Clock clock;

    StripeVerifier(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return "stripe";
    }

    @Override
    public void checkConfig(JsonNode config) {
        VerifierOptions.allowOnly(this, config, TOLERANCE_OPTION);
        try {
            toleranceSeconds(config);
        } catch (IllegalArgumentException e) {
            throw VerifierOptions.cannotUse(this, e.getMessage());
        }
    }

    @Override
    public VerificationResult verify(WebhookRequest request, byte[] secret, JsonNode config) {
        long tolerance;
        try {
            tolerance = toleranceSeconds(config);
        } catch (IllegalArgumentException e) {
            return VerificationResult.rejected(
                    "The stripe verifier is not configured correctly: " + e.getMessage());
        }
        if (secret == null || secret.length == 0) {
            return VerificationResult.rejected("The source has no signing secret");
        }
        List<String> values = request.headerValues(SIGNATURE_HEADER);
        if (values.isEmpty()) {
            return VerificationResult.rejected("The " + SIGNATURE_HEADER + " header is missing");
        }
        VerificationResult firstRejection = null;
        for (String value : values) {
            VerificationResult result = check(value, request.body(), secret, tolerance);
            if (result.isVerified()) {
                return result;
            }
            if (firstRejection == null) {
                firstRejection = result;
            }
        }
        return firstRejection;
    }

    @Override
    public List<String> signatureHeaders(JsonNode config) {
        return List.of(SIGNATURE_HEADER);
    }

    /** The {@code id} of the event: the top-level {@code id} of the JSON body. */
    @Override
    public Optional<String> providerEventId(WebhookRequest request) {
        // Reads only as far as the id and builds no tree, so a large body costs little.
        try (JsonParser parser = JsonMapper.shared().createParser(request.body())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return Optional.empty();
            }
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                String name = parser.currentName();
                JsonToken value = parser.nextToken();
                if ("id".equals(name)) {
                    return value == JsonToken.VALUE_STRING
                            ? Optional.of(parser.getString().strip()).filter(id -> !id.isEmpty())
                            : Optional.empty();
                }
                parser.skipChildren();
            }
            return Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    private VerificationResult check(
            String headerValue, byte[] body, byte[] secret, long tolerance) {
        SignatureHeader header = SignatureHeader.parse(headerValue);
        if (header.timestamp() == null) {
            return VerificationResult.rejected(
                    "The " + SIGNATURE_HEADER + " header does not have one valid timestamp");
        }
        if (header.signatures().isEmpty()) {
            return VerificationResult.rejected(
                    "The " + SIGNATURE_HEADER + " header has no v1 signature");
        }
        // The timestamp goes in as the text that was sent, not as the number it stands for.
        byte[] expected =
                Hmac.compute(
                        Hmac.Algorithm.SHA256,
                        secret,
                        header.timestamp().getBytes(StandardCharsets.US_ASCII),
                        DOT,
                        body);
        boolean matches = false;
        for (byte[] signature : header.signatures()) {
            matches |= Hmac.matches(expected, signature);
        }
        if (!matches) {
            return VerificationResult.rejected(
                    "No v1 signature in the " + SIGNATURE_HEADER + " header matches");
        }
        long age = clock.instant().getEpochSecond() - Long.parseLong(header.timestamp());
        if (age > tolerance) {
            return VerificationResult.rejected(
                    "The timestamp in the %s header is older than the tolerance of %d seconds"
                            .formatted(SIGNATURE_HEADER, tolerance));
        }
        if (age < -tolerance) {
            return VerificationResult.rejected(
                    ("The timestamp in the %s header is further in the future than the tolerance"
                                    + " of %d seconds. Check the clock of the server")
                            .formatted(SIGNATURE_HEADER, tolerance));
        }
        return VerificationResult.verified();
    }

    private static long toleranceSeconds(JsonNode config) {
        JsonNode value = config == null ? null : config.get(TOLERANCE_OPTION);
        if (value == null || value.isNull()) {
            return DEFAULT_TOLERANCE_SECONDS;
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) {
            throw new IllegalArgumentException(
                    "\"" + TOLERANCE_OPTION + "\" must be a whole number of at least 1");
        }
        return value.longValue();
    }

    /**
     * The parts of a {@code Stripe-Signature} header that count.
     *
     * @param timestamp the {@code t} entry as it was sent, or {@code null} if the header does not
     *     have exactly one that is a number
     * @param signatures the {@code v1} entries that are hex
     */
    private record SignatureHeader(String timestamp, List<byte[]> signatures) {

        static SignatureHeader parse(String headerValue) {
            String timestamp = null;
            int timestamps = 0;
            List<byte[]> signatures = new ArrayList<>();
            for (String entry : headerValue.split(",")) {
                int equals = entry.indexOf('=');
                if (equals < 0) {
                    continue;
                }
                String key = entry.substring(0, equals).strip();
                String value = entry.substring(equals + 1).strip();
                if (key.equals("t")) {
                    timestamps++;
                    timestamp = isTimestamp(value) ? value : null;
                } else if (key.equals("v1") && !value.isEmpty()) {
                    Hmac.parseHex(value).ifPresent(signatures::add);
                }
            }
            return new SignatureHeader(timestamps == 1 ? timestamp : null, signatures);
        }

        private static boolean isTimestamp(String value) {
            if (value.isEmpty() || value.length() > MAX_TIMESTAMP_DIGITS) {
                return false;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            return true;
        }
    }
}
