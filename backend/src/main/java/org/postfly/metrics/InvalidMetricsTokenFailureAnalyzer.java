package org.postfly.metrics;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a token of the metrics that cannot be used into a short startup message, instead of a stack
 * trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidMetricsTokenFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidMetricsTokenException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidMetricsTokenException cause) {
        return new FailureAnalysis(
                cause.getMessage(),
                "Set %s to a random text of %d characters or more, such as the output of"
                                .formatted(MetricsToken.VARIABLE, MetricsToken.SHORTEST)
                        + " `openssl rand -hex 32`, or leave it out to keep the metrics closed.",
                cause);
    }
}
