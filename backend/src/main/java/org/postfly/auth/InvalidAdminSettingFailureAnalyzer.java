package org.postfly.auth;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns settings for the admin account that cannot be used into a short startup message, instead of
 * a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidAdminSettingFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidAdminSettingException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidAdminSettingException cause) {
        return new FailureAnalysis(cause.getMessage(), cause.action(), cause);
    }
}
