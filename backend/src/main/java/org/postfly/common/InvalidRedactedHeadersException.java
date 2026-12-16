package org.postfly.common;

/** The list of headers whose values are not shown has an entry that cannot be used. */
public class InvalidRedactedHeadersException extends RuntimeException {

    public InvalidRedactedHeadersException(String message) {
        super(message);
    }
}
