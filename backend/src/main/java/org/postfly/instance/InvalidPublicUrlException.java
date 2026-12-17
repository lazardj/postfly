package org.postfly.instance;

/** The public address of Postfly in the settings is not one. */
public class InvalidPublicUrlException extends RuntimeException {

    public InvalidPublicUrlException(String message) {
        super(message);
    }
}
