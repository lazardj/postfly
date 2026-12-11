package org.postfly.crypto;

import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Reads the AES-256 key from its configured form: the Base64 encoding of 32 bytes. */
final class EncryptionKey {

    static final String VARIABLE = "POSTFLY_ENCRYPTION_KEY";

    private static final int KEY_BYTES = 32;

    private EncryptionKey() {}

    /**
     * @throws InvalidEncryptionKeyException if the value is missing, is not Base64, or does not
     *     decode to 32 bytes
     */
    static SecretKey parse(String base64) {
        if (base64 == null || base64.isBlank()) {
            throw new InvalidEncryptionKeyException(VARIABLE + " is not set.");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            // The cause is left out on purpose: its message quotes characters of the key.
            throw new InvalidEncryptionKeyException(VARIABLE + " is not valid Base64.");
        }
        try {
            if (bytes.length != KEY_BYTES) {
                throw new InvalidEncryptionKeyException(
                        VARIABLE
                                + " must be the Base64 form of exactly "
                                + KEY_BYTES
                                + " bytes, but it decodes to "
                                + bytes.length
                                + ".");
            }
            return new SecretKeySpec(bytes, "AES");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
