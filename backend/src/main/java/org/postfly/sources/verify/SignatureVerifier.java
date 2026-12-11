package org.postfly.sources.verify;

import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Checks that a webhook really comes from the provider a source expects.
 *
 * <p>To add a provider, write one class that implements this interface and annotate it with
 * {@code @Component}. The {@link VerifierRegistry} finds it by its {@link #name()}. The guide in
 * {@code docs/adding-a-verifier.md} goes through it step by step.
 *
 * <p>Implementations must be safe to call from many threads, must compare signatures in constant
 * time ({@link Hmac#matches}), and must not make network calls.
 */
public interface SignatureVerifier {

    /** The value of a source's {@code verifier} field that selects this verifier. */
    String name();

    /**
     * @param request the webhook as it was received
     * @param secret the source's signing secret, or {@code null} if it has none
     * @param config the source's verifier options, a JSON object that may be empty
     */
    VerificationResult verify(WebhookRequest request, byte[] secret, JsonNode config);

    /**
     * The id the provider gave this webhook, if it gives one. A source that deduplicates by
     * provider id uses it to recognize a webhook that is sent again.
     */
    default Optional<String> providerEventId(WebhookRequest request) {
        return Optional.empty();
    }
}
