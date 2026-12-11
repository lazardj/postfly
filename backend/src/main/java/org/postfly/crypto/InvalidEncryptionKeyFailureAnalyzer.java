package org.postfly.crypto;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a missing or invalid encryption key into a short startup message that says how to fix it,
 * instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidEncryptionKeyFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidEncryptionKeyException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidEncryptionKeyException cause) {
        String action =
                """
                Set %s to the Base64 form of 32 random bytes. Generate one with:

                    openssl rand -base64 32

                Keep the key safe and use the same one on every start. Postfly encrypts the \
                secrets it stores with this key and cannot read them without it.\
                """
                        .formatted(EncryptionKey.VARIABLE);
        return new FailureAnalysis(cause.getMessage(), action, cause);
    }
}
