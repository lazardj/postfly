package org.postfly.instance;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a public address that cannot be used into a short startup message that says how to write
 * one, instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidPublicUrlFailureAnalyzer extends AbstractFailureAnalyzer<InvalidPublicUrlException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidPublicUrlException cause) {
        String action =
                """
                Set %s to the address at which Postfly is reached from outside, for example:

                    %s=https://postfly.example.com

                It starts with http:// or https://, and it has no user name, no password, no \
                query string and no fragment. Leave the variable out if Postfly is reached at \
                http://localhost:8080.\
                """
                        .formatted(PublicUrl.VARIABLE, PublicUrl.VARIABLE);
        return new FailureAnalysis(cause.getMessage(), action, cause);
    }
}
