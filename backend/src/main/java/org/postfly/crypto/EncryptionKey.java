package org.postfly.crypto;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** The AES-256 key in its written form: the Base64 encoding of 32 bytes. */
final class EncryptionKey {

    static final String VARIABLE = "POSTFLY_ENCRYPTION_KEY";

    private static final int KEY_BYTES = 32;

    private EncryptionKey() {}

    /**
     * @param base64 the written form of a key
     * @param what where the text comes from, as the message is to name it
     * @param action what to do about a text that is no key
     * @throws InvalidEncryptionKeyException if the text is empty, is not Base64, or does not decode
     *     to 32 bytes
     */
    static SecretKey parse(String base64, String what, String action) {
        if (base64 == null || base64.isBlank()) {
            throw new InvalidEncryptionKeyException(what + " is empty.", action);
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            // The cause is left out on purpose: its message quotes characters of the key.
            throw new InvalidEncryptionKeyException(what + " is not valid Base64.", action);
        }
        try {
            if (bytes.length != KEY_BYTES) {
                throw new InvalidEncryptionKeyException(
                        what
                                + " must be the Base64 form of exactly "
                                + KEY_BYTES
                                + " bytes, but it decodes to "
                                + bytes.length
                                + ".",
                        action);
            }
            return new SecretKeySpec(bytes, "AES");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    static SecretKey generate(SecureRandom random) {
        byte[] bytes = new byte[KEY_BYTES];
        random.nextBytes(bytes);
        try {
            return new SecretKeySpec(bytes, "AES");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** The written form of a key, as {@link #parse} reads it. */
    static String base64(SecretKey key) {
        byte[] bytes = key.getEncoded();
        try {
            return Base64.getEncoder().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
