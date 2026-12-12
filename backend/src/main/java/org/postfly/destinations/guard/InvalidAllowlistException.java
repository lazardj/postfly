package org.postfly.destinations.guard;

/** The destination allowlist in the settings has an entry that cannot be used. */
public class InvalidAllowlistException extends RuntimeException {

    public InvalidAllowlistException(String message) {
        super(message);
    }
}
