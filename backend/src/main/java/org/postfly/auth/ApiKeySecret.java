package org.postfly.auth;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * The secret of an API key: whoever sends it may use the API.
 *
 * <p>A key is {@code pf_} and 43 letters and digits that are picked at random, which is a little
 * more than 256 bits. The start says what it is, to a person and to a tool that looks for secrets
 * in code. There are letters and digits only, so that a double click selects all of it.
 *
 * <p>The database stores the hash of a key, not the key (see {@link Sha256}), and its first
 * characters, which tell the keys in a list apart.
 */
final class ApiKeySecret {

    /** What every key starts with. */
    static final String START = "pf_";

    private static final String LETTERS_AND_DIGITS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private static final int RANDOM_CHARACTERS = 43;

    /** How many of the random characters are shown. What is left is still more than 200 bits. */
    private static final int SHOWN = 8;

    private static final Pattern FORM = Pattern.compile("pf_[A-Za-z0-9]{43}");

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeySecret() {}

    static String create() {
        StringBuilder key = new StringBuilder(START);
        for (int i = 0; i < RANDOM_CHARACTERS; i++) {
            key.append(LETTERS_AND_DIGITS.charAt(RANDOM.nextInt(LETTERS_AND_DIGITS.length())));
        }
        return key.toString();
    }

    /** Whether the text has the form of a key. What has not is not worth a look at the database. */
    static boolean hasTheForm(String text) {
        return text != null && FORM.matcher(text).matches();
    }

    /**
     * The start of the key that is stored and shown, for example {@code pf_ab12cd34}.
     *
     * @param key a key as {@link #create} returns it
     */
    static String prefixOf(String key) {
        return key.substring(0, START.length() + SHOWN);
    }

    /** What the database stores for a key: its SHA-256 hash, in hex. */
    static String hash(String key) {
        return Sha256.hex(key);
    }
}
