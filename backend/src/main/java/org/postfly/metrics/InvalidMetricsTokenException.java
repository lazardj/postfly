package org.postfly.metrics;

/** The token of the metrics is one that Postfly does not take. The message does not repeat it. */
public class InvalidMetricsTokenException extends RuntimeException {

    InvalidMetricsTokenException(String message) {
        super(message);
    }
}
