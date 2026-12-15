package org.postfly.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * The secret in the session cookie: whoever sends it is the user who signed in.
 *
 * <p>A token is 256 random bits. The database stores its SHA-256 hash, not the token. A password
 * needs a slow hash, because people choose passwords that can be guessed. A token cannot be
 * guessed, so a fast hash is enough, and it is computed for every request.
 */
final class SessionToken {

    private static final int BYTES = 32;

    /** The letters of Base64 for URLs, as many as 32 bytes need without padding. */
    private static final Pattern FORM = Pattern.compile("[A-Za-z0-9_-]{43}");

    private static final SecureRandom RANDOM = new SecureRandom();

    private SessionToken() {}

    static String create() {
        byte[] random = new byte[BYTES];
        RANDOM.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    /**
     * Whether the text has the form of a token. What has not is not worth a look at the database.
     */
    static boolean hasTheForm(String text) {
        return text != null && FORM.matcher(text).matches();
    }

    /** What the database stores for a token: its SHA-256 hash, in hex. */
    static String hash(String token) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
