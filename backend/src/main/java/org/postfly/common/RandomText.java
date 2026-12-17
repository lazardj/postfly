package org.postfly.common;

import java.security.SecureRandom;

/** Makes the random part of a secret that Postfly hands out, such as an API key. */
public final class RandomText {

    private static final String LETTERS_AND_DIGITS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private static final SecureRandom RANDOM = new SecureRandom();

    private RandomText() {}

    /**
     * Letters and digits that are picked at random, each with the same chance. One character is a
     * little less than 6 bits, so 43 of them are a little more than 256 bits.
     *
     * <p>There are letters and digits only, so that a double click selects all of it and nothing in
     * it needs escaping, wherever it is pasted.
     */
    public static String lettersAndDigits(int length) {
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append(LETTERS_AND_DIGITS.charAt(RANDOM.nextInt(LETTERS_AND_DIGITS.length())));
        }
        return text.toString();
    }
}
