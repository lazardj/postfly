package org.postfly.logging;

/** {@code POSTFLY_LOG_FORMAT} has a value that is not a form of the log. */
public class InvalidLogFormatException extends RuntimeException {

    InvalidLogFormatException(String message) {
        super(message);
    }
}
