package org.postfly.crypto;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a start without a usable encryption key into a short message that says what happened and
 * how to fix it, instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidEncryptionKeyFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidEncryptionKeyException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidEncryptionKeyException cause) {
        return new FailureAnalysis(cause.getMessage(), cause.getAction(), cause);
    }
}
