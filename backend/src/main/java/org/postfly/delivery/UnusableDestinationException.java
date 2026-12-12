package org.postfly.delivery;

/**
 * A destination's settings cannot be turned into a request: its URL, its headers or its signing
 * secret. The message says what is wrong, in words for the people who look at the delivery. It
 * never contains the value of a header or the secret.
 */
final class UnusableDestinationException extends Exception {

    UnusableDestinationException(String message) {
        super(message);
    }
}
