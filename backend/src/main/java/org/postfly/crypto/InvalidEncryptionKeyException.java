package org.postfly.crypto;

/**
 * Postfly has no encryption key that it can use for its database. Thrown at startup, so the
 * application does not start without a working key. Neither text ever has the key.
 */
public class InvalidEncryptionKeyException extends RuntimeException {

    private final String action;

    /**
     * @param message what is wrong
     * @param action what whoever runs the instance can do about it
     */
    public InvalidEncryptionKeyException(String message, String action) {
        super(message);
        this.action = action;
    }

    public String getAction() {
        return action;
    }
}
