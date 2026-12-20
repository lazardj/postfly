package org.postfly.logging;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a form of the log that Postfly does not know into a short startup message, instead of a
 * stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidLogFormatFailureAnalyzer extends AbstractFailureAnalyzer<InvalidLogFormatException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidLogFormatException cause) {
        return new FailureAnalysis(
                cause.getMessage(),
                "Set "
                        + LogFormat.VARIABLE
                        + " to json for a log with a JSON object on each line, or leave it out for"
                        + " a log of text.",
                cause);
    }
}
