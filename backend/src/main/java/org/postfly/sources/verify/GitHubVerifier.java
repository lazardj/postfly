package org.postfly.sources.verify;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Verifies webhooks from GitHub.
 *
 * <p>GitHub signs the request body with HMAC-SHA256, with the webhook's secret as the key, and
 * sends the result as {@code X-Hub-Signature-256: sha256=<hex>}. It signs only when the webhook has
 * a secret, so the source needs the same secret as the webhook on GitHub. The older {@code
 * X-Hub-Signature} header (SHA-1) is not accepted.
 *
 * <p>The {@code X-GitHub-Delivery} header identifies a delivery. A delivery that is sent again from
 * GitHub keeps its id, so a source that deduplicates by provider id stores it once.
 *
 * <p>This verifier has no options.
 *
 * @see <a href="https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries">
 *     Validating webhook deliveries</a>
 */
@Component
class GitHubVerifier implements SignatureVerifier {

    static final String SIGNATURE_HEADER = "X-Hub-Signature-256";
    static final String OLDER_SIGNATURE_HEADER = "X-Hub-Signature";
    static final String DELIVERY_HEADER = "X-GitHub-Delivery";

    private static final String SIGNATURE_PREFIX = "sha256=";

    @Override
    public String name() {
        return "github";
    }

    @Override
    public VerificationResult verify(WebhookRequest request, byte[] secret, JsonNode config) {
        if (secret == null || secret.length == 0) {
            return VerificationResult.rejected("The source has no signing secret");
        }
        List<String> values = request.headerValues(SIGNATURE_HEADER);
        if (values.isEmpty()) {
            return VerificationResult.rejected(
                    "The "
                            + SIGNATURE_HEADER
                            + " header is missing. GitHub sends it only when the webhook has a"
                            + " secret");
        }
        byte[] expected = Hmac.compute(Hmac.Algorithm.SHA256, secret, request.body());
        for (String value : values) {
            Optional<byte[]> provided = signatureIn(value);
            if (provided.isPresent() && Hmac.matches(expected, provided.get())) {
                return VerificationResult.verified();
            }
        }
        return VerificationResult.rejected(
                "The signature in the " + SIGNATURE_HEADER + " header does not match");
    }

    @Override
    public Optional<String> providerEventId(WebhookRequest request) {
        return request.header(DELIVERY_HEADER).map(String::strip).filter(id -> !id.isEmpty());
    }

    /** Also the older header: GitHub still sends it, signed with the same secret. */
    @Override
    public List<String> signatureHeaders(JsonNode config) {
        return List.of(SIGNATURE_HEADER, OLDER_SIGNATURE_HEADER);
    }

    private static Optional<byte[]> signatureIn(String headerValue) {
        String value = headerValue.strip();
        if (!value.startsWith(SIGNATURE_PREFIX)) {
            return Optional.empty();
        }
        return Hmac.parseHex(value.substring(SIGNATURE_PREFIX.length()));
    }
}
