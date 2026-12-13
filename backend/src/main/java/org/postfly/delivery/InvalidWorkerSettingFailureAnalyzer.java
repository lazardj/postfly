package org.postfly.delivery;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a worker setting that cannot be used into a short startup message, instead of a stack
 * trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidWorkerSettingFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidWorkerSettingException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidWorkerSettingException cause) {
        String action =
                "Set %s to 1 or more, or leave it out to use the default. To run an instance that"
                                .formatted(cause.variable())
                        + " sends no deliveries, set POSTFLY_WORKER_ENABLED to false.";
        return new FailureAnalysis(cause.getMessage(), action, cause);
    }
}
