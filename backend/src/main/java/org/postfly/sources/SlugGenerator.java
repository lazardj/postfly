package org.postfly.sources;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * Makes the random slug a source gets when the user does not choose one.
 *
 * <p>A slug is the only thing that protects a source without signature verification, so it has to
 * be unguessable: 16 characters from an alphabet of 27 give about 76 bits of randomness. The
 * alphabet has no vowels, so a slug cannot spell a word, and none of the digits that read like
 * letters (0, 1, 3).
 */
@Component
public class SlugGenerator {

    static final int LENGTH = 16;

    private static final char[] ALPHABET = "bcdfghjklmnpqrstvwxz2456789".toCharArray();

    private final SecureRandom random = new SecureRandom();

    public String generate() {
        char[] slug = new char[LENGTH];
        for (int i = 0; i < LENGTH; i++) {
            slug[i] = ALPHABET[random.nextInt(ALPHABET.length)];
        }
        return new String(slug);
    }
}
