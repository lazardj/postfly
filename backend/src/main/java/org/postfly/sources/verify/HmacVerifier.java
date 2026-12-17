package org.postfly.sources.verify;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import org.postfly.common.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Verifies a signature that is the HMAC of the request body, sent in a header. This covers most
 * providers that have no verifier of their own.
 *
 * <p>Options, in the source's verifier config:
 *
 * <ul>
 *   <li>{@code header} (required): the header that carries the signature
 *   <li>{@code algorithm}: {@code sha256} (default), {@code sha1} or {@code sha512}
 *   <li>{@code encoding}: {@code hex} (default) or {@code base64}
 *   <li>{@code prefix}: text in front of the signature, for example {@code sha256=}
 * </ul>
 */
@Component
class HmacVerifier implements SignatureVerifier {

    static final int PREFIX_MAX = 100;

    private static final String HEADER = "header";
    private static final String ALGORITHM = "algorithm";
    private static final String ENCODING = "encoding";
    private static final String PREFIX = "prefix";

    @Override
    public String name() {
        return "hmac";
    }

    /**
     * Stricter than {@link #verify}, which makes do with what it finds: the header must be a name
     * that a header can have, as it is, and the prefix must be short and on one line.
     */
    @Override
    public void checkConfig(JsonNode config) {
        VerifierOptions.allowOnly(this, config, HEADER, ALGORITHM, ENCODING, PREFIX);
        Options options;
        try {
            options = Options.from(config);
        } catch (IllegalArgumentException e) {
            throw VerifierOptions.cannotUse(this, e.getMessage());
        }
        if (!Header.isName(config.get(HEADER).stringValue())) {
            throw VerifierOptions.cannotUse(
                    this, "\"header\" must be the name of an HTTP header, such as X-Signature");
        }
        String prefix = options.prefix();
        if (prefix != null
                && (prefix.length() > PREFIX_MAX
                        || prefix.chars().anyMatch(Character::isISOControl))) {
            throw VerifierOptions.cannotUse(
                    this,
                    "\"prefix\" can have up to %d characters, and no line breaks or other control"
                                    .formatted(PREFIX_MAX)
                            + " characters");
        }
    }

    @Override
    public VerificationResult verify(WebhookRequest request, byte[] secret, JsonNode config) {
        Options options;
        try {
            options = Options.from(config);
        } catch (IllegalArgumentException e) {
            return VerificationResult.rejected(
                    "The hmac verifier is not configured correctly: " + e.getMessage());
        }
        if (secret == null || secret.length == 0) {
            return VerificationResult.rejected("The source has no signing secret");
        }
        List<String> values = request.headerValues(options.header());
        if (values.isEmpty()) {
            return VerificationResult.rejected("The " + options.header() + " header is missing");
        }
        byte[] expected = Hmac.compute(options.algorithm(), secret, request.body());
        for (String value : values) {
            Optional<byte[]> provided = options.decode(value);
            if (provided.isPresent() && Hmac.matches(expected, provided.get())) {
                return VerificationResult.verified();
            }
        }
        return VerificationResult.rejected(
                "The signature in the " + options.header() + " header does not match");
    }

    /** The header that the source's options name. */
    @Override
    public List<String> signatureHeaders(JsonNode config) {
        try {
            return List.of(Options.from(config).header());
        } catch (IllegalArgumentException e) {
            // Options that cannot be read name no header, and no webhook is verified by them.
            return List.of();
        }
    }

    private enum Encoding {
        HEX,
        BASE64
    }

    private record Options(
            String header, Hmac.Algorithm algorithm, Encoding encoding, String prefix) {

        static Options from(JsonNode config) {
            String header = text(config, HEADER);
            if (header == null || header.isBlank()) {
                throw new IllegalArgumentException("\"header\" is required");
            }
            return new Options(
                    header.strip(),
                    choice(config, ALGORITHM, Hmac.Algorithm.class, Hmac.Algorithm.SHA256),
                    choice(config, ENCODING, Encoding.class, Encoding.HEX),
                    text(config, PREFIX));
        }

        /** The signature bytes in a header value, or empty if the value is not well formed. */
        Optional<byte[]> decode(String headerValue) {
            String signature = headerValue.strip();
            if (prefix != null && !prefix.isEmpty()) {
                if (!signature.startsWith(prefix)) {
                    return Optional.empty();
                }
                signature = signature.substring(prefix.length());
            }
            return encoding == Encoding.HEX
                    ? Hmac.parseHex(signature)
                    : Hmac.parseBase64(signature);
        }

        private static String text(JsonNode config, String field) {
            JsonNode value = config == null ? null : config.get(field);
            if (value == null || value.isNull()) {
                return null;
            }
            if (!value.isString()) {
                throw new IllegalArgumentException("\"" + field + "\" must be a string");
            }
            return value.stringValue();
        }

        private static <E extends Enum<E>> E choice(
                JsonNode config, String field, Class<E> type, E fallback) {
            String value = text(config, field);
            if (value == null) {
                return fallback;
            }
            for (E constant : type.getEnumConstants()) {
                if (constant.name().equals(value.toUpperCase(Locale.ROOT))) {
                    return constant;
                }
            }
            // Without the value: this text is shown to whoever sets the options.
            throw new IllegalArgumentException(
                    "\"%s\" must be one of: %s"
                            .formatted(
                                    field,
                                    Arrays.stream(type.getEnumConstants())
                                            .map(constant ->
                                                    constant.name().toLowerCase(Locale.ROOT))
                                            .collect(Collectors.joining(", "))));
        }
    }
}
