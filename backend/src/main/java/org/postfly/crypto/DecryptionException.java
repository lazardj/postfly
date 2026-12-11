package org.postfly.crypto;

/**
 * A stored value could not be decrypted: it was changed, cut short, or encrypted with a different
 * key. The message never contains the value or the key.
 */
public class DecryptionException extends RuntimeException {

    public DecryptionException(String message) {
        super(message);
    }
}
