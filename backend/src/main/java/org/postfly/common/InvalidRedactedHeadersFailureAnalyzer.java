package org.postfly.common;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a list of headers that cannot be used into a short startup message that says how to write
 * one, instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidRedactedHeadersFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidRedactedHeadersException> {

    @Override
    protected FailureAnalysis analyze(
            Throwable rootFailure, InvalidRedactedHeadersException cause) {
        String action =
                """
                Set %s to the names of the headers whose values the API must not show, with \
                commas between them, for example:
                    %s=Authorization,Cookie,X-My-Signature
                Leave the variable out for the headers that Postfly hides by itself. Set it to \
                nothing to have every value shown.\
                """
                        .formatted(RedactedHeaders.VARIABLE, RedactedHeaders.VARIABLE);
        return new FailureAnalysis(cause.getMessage(), action, cause);
    }
}
