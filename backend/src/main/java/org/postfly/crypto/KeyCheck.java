package org.postfly.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * What a database keeps of the encryption key that it was set up with, to tell that key from every
 * other one: the HMAC-SHA256 of a fixed text with the key, in hex. It is not the key, and it cannot
 * be turned back into it.
 */
final class KeyCheck {

    /** The name of the row in {@code instance_settings}. */
    static final String NAME = "encryption_key_check";

    private static final String ALGORITHM = "HmacSHA256";

    /** Another text here makes every database refuse its key. Never change it. */
    private static final byte[] TEXT = "postfly-key-check-v1".getBytes(StandardCharsets.US_ASCII);

    private KeyCheck() {}

    static String of(SecretKey key) {
        byte[] bytes = key.getEncoded();
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(bytes, ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(TEXT));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available.", e);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Whether the check that a database has is the one of this key. */
    static boolean matches(String stored, SecretKey key) {
        return MessageDigest.isEqual(
                stored.getBytes(StandardCharsets.UTF_8), of(key).getBytes(StandardCharsets.UTF_8));
    }
}
