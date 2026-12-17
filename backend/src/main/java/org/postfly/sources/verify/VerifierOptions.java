package org.postfly.sources.verify;

import java.util.List;
import tools.jackson.databind.JsonNode;

/** What a verifier needs for {@link SignatureVerifier#checkConfig}. */
final class VerifierOptions {

    private VerifierOptions() {}

    /**
     * Checks that the options are a JSON object, and that it has no option but the ones named. An
     * option that the verifier does not have is most often a misspelled one, and it would do
     * nothing without a word.
     *
     * @param config the options. {@code null} counts as none.
     * @param options the names of the options that the verifier has. None: it has no options.
     * @throws InvalidVerifierConfigException if the options are something else
     */
    static void allowOnly(SignatureVerifier verifier, JsonNode config, String... options) {
        if (config == null || config.isNull()) {
            return;
        }
        if (!config.isObject()) {
            throw new InvalidVerifierConfigException(
                    "The options of the %s verifier must be a JSON object."
                            .formatted(verifier.name()));
        }
        List<String> known = List.of(options);
        if (known.containsAll(config.propertyNames())) {
            return;
        }
        throw new InvalidVerifierConfigException(
                known.isEmpty()
                        ? "The %s verifier has no options.".formatted(verifier.name())
                        : "The %s verifier has these options and no others: %s."
                                .formatted(verifier.name(), String.join(", ", known)));
    }

    /**
     * @param problem what is wrong, for example {@code "header" is required}: fixed text, with
     *     nothing of the values in it
     */
    static InvalidVerifierConfigException cannotUse(SignatureVerifier verifier, String problem) {
        return new InvalidVerifierConfigException(
                "The %s verifier cannot use these options: %s."
                        .formatted(verifier.name(), problem));
    }
}
