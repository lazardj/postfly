package org.postfly.sources.verify;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC helpers for verifiers. */
public final class Hmac {

    public enum Algorithm {
        SHA1("HmacSHA1"),
        SHA256("HmacSHA256"),
        SHA512("HmacSHA512");

        private final String jcaName;

        Algorithm(String jcaName) {
            this.jcaName = jcaName;
        }
    }

    private Hmac() {}

    /** The HMAC of the parts joined together, in the order given. */
    public static byte[] compute(Algorithm algorithm, byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance(algorithm.jcaName);
            mac.init(new SecretKeySpec(key, algorithm.jcaName));
            for (byte[] part : parts) {
                mac.update(part);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(algorithm.jcaName + " is not available", e);
        }
    }

    /** The bytes that a signature written in hex stands for, or empty if the text is not hex. */
    public static Optional<byte[]> parseHex(String text) {
        try {
            return Optional.of(HexFormat.of().parseHex(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The bytes that a signature written in Base64 stands for, or empty if it is not Base64. */
    public static Optional<byte[]> parseBase64(String text) {
        try {
            return Optional.of(Base64.getDecoder().decode(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Compares two signatures in constant time, so the time taken does not reveal how much of a
     * forged signature is right.
     */
    public static boolean matches(byte[] expected, byte[] provided) {
        return MessageDigest.isEqual(expected, provided);
    }
}
