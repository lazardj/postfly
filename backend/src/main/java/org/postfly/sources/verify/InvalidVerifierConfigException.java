package org.postfly.sources.verify;

/**
 * The options that someone wants a source to have cannot be used by its verifier. The message is
 * written for that person: a whole sentence that says what is wrong. It is built from fixed text
 * and the names of the options, never from their values, so it is safe to show.
 */
public class InvalidVerifierConfigException extends RuntimeException {

    public InvalidVerifierConfigException(String message) {
        super(message);
    }
}
