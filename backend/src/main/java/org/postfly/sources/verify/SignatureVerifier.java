package org.postfly.sources.verify;

import java.util.List;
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
     * Checks the options that someone wants a source to have, before the source is saved. A mistake
     * in them then shows at once, and not as webhooks that are rejected later.
     *
     * <p>Without this method a verifier has no options: it accepts an empty object only. A verifier
     * with options checks all of them here, and refuses an option that it does not have ({@link
     * VerifierOptions#allowOnly}).
     *
     * @param config the options, a JSON object that may be empty
     * @throws InvalidVerifierConfigException if the options cannot be used
     */
    default void checkConfig(JsonNode config) {
        VerifierOptions.allowOnly(this, config);
    }

    /**
     * The id the provider gave this webhook, if it gives one. A source that deduplicates by
     * provider id uses it to recognize a webhook that is sent again.
     */
    default Optional<String> providerEventId(WebhookRequest request) {
        return Optional.empty();
    }

    /**
     * The headers that carry the signature of a webhook for a source with these options. The API
     * shows such a header of an event by its name and leaves its value out: with the body, a
     * signature is what it takes to send the webhook again.
     *
     * <p>Name every header that carries a signature, also one that {@link #verify} does not go by.
     * Without this method a verifier names none, as one that checks nothing.
     *
     * @param config the source's verifier options, a JSON object that may be empty
     * @return the names, in any case. None if the options name no header.
     */
    default List<String> signatureHeaders(JsonNode config) {
        return List.of();
    }
}
