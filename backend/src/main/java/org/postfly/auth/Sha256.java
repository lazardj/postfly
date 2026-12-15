package org.postfly.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The hash that the database stores in place of a text that it must not hold as it is: the token of
 * a session, an API key, the email address of a sign-in that failed.
 *
 * <p>A password needs a slow hash, because people choose passwords that can be guessed. A token or
 * a key is 256 random bits and cannot be guessed, so a fast hash is enough, and it is computed for
 * every request.
 */
final class Sha256 {

    private Sha256() {}

    /** The SHA-256 hash of the text, in hex: 64 characters. */
    static String hex(String text) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
