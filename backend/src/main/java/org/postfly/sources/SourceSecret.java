package org.postfly.sources;

import org.postfly.common.InvalidInputException;
import org.postfly.common.RandomText;

/**
 * The signing secret of a source: the key that its provider signs webhooks with.
 *
 * <p>Where the provider makes the secret, as Stripe does, a person enters it. Where a person
 * chooses it, as on GitHub, Postfly can make one ({@link #create}). Either way the database has it
 * encrypted, and the API never gives it out again: it says whether there is one, and shows its last
 * characters to recognize it by ({@link #hintOf}).
 */
final class SourceSecret {

    /** The field of the secret, as the API calls it. */
    static final String FIELD = "secret";

    /** The longest secret that can be entered, in characters. */
    static final int MAX = 1000;

    /** How many characters a secret that Postfly makes has: a little more than 256 bits. */
    static final int MADE = 43;

    /** How many characters of a secret are shown, from its end. */
    static final int SHOWN = 4;

    /** A shorter secret shows nothing: what is shown is at most a quarter of it. */
    static final int SHORTEST_THAT_SHOWS = 4 * SHOWN;

    private SourceSecret() {}

    /** A new random secret, of letters and digits. */
    static String create() {
        return RandomText.lettersAndDigits(MADE);
    }

    /**
     * Checks a secret that someone entered. It is taken as it is or not at all: a secret that was
     * changed on the way in, even by a space, verifies nothing.
     *
     * @return the secret
     * @throws InvalidInputException if it cannot be a secret. The message does not repeat it.
     */
    static String checked(String secret) {
        if (secret == null || secret.isEmpty()) {
            throw new InvalidInputException(
                    FIELD,
                    "The secret cannot be empty. For a source without a secret, send null or leave"
                            + " the field out.");
        }
        if (!secret.strip().equals(secret)
                || secret.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidInputException(
                    FIELD,
                    "The secret cannot start or end with a space, and it cannot have line breaks or"
                            + " other control characters.");
        }
        if (secret.codePointCount(0, secret.length()) > MAX) {
            throw new InvalidInputException(
                    FIELD, "The secret can have up to %d characters.".formatted(MAX));
        }
        return secret;
    }

    /**
     * The end of a secret, to recognize it by: its last {@value #SHOWN} characters.
     *
     * @return the end, or {@code null} for a secret of fewer than {@value #SHORTEST_THAT_SHOWS}
     *     characters, of which that would be too large a part
     */
    static String hintOf(String secret) {
        int length = secret.codePointCount(0, secret.length());
        if (length < SHORTEST_THAT_SHOWS) {
            return null;
        }
        return secret.substring(secret.offsetByCodePoints(0, length - SHOWN));
    }
}
