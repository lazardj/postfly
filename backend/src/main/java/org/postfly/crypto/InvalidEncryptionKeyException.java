package org.postfly.crypto;

/**
 * {@code POSTFLY_ENCRYPTION_KEY} is missing or unusable. Thrown at startup, so the application does
 * not start without a working key. The message never contains the key.
 */
public class InvalidEncryptionKeyException extends RuntimeException {

    public InvalidEncryptionKeyException(String message) {
        super(message);
    }
}
