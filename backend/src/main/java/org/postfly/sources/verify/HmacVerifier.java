package org.postfly.sources.verify;

import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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

    @Override
    public String name() {
        return "hmac";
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

    private enum Encoding {
        HEX,
        BASE64
    }

    private record Options(
            String header, Hmac.Algorithm algorithm, Encoding encoding, String prefix) {

        static Options from(JsonNode config) {
            String header = text(config, "header");
            if (header == null || header.isBlank()) {
                throw new IllegalArgumentException("\"header\" is required");
            }
            return new Options(
                    header.strip(),
                    choice(config, "algorithm", Hmac.Algorithm.class, Hmac.Algorithm.SHA256),
                    choice(config, "encoding", Encoding.class, Encoding.HEX),
                    text(config, "prefix"));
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
            try {
                return Optional.of(
                        encoding == Encoding.HEX
                                ? HexFormat.of().parseHex(signature)
                                : Base64.getDecoder().decode(signature));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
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
            throw new IllegalArgumentException("\"" + field + "\" has an unknown value: " + value);
        }
    }
}
