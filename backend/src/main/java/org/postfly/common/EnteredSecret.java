package org.postfly.common;

/**
 * The rules for a secret that someone enters, such as the signing secret of a source or of a
 * destination, and what the API shows of it afterwards.
 *
 * <p>A secret is taken as it is or not at all: one that was changed on the way in, even by a space,
 * signs and verifies nothing. No answer gives it out again. An answer says whether there is one,
 * and shows its last characters to recognize it by ({@link #hintOf}).
 */
public final class EnteredSecret {

    /** The longest secret that can be entered, in characters. */
    public static final int MAX = 1000;

    /** How many characters of a secret are shown, from its end. */
    public static final int SHOWN = 4;

    /** A shorter secret shows nothing: what is shown is at most a quarter of it. */
    public static final int SHORTEST_THAT_SHOWS = 4 * SHOWN;

    private EnteredSecret() {}

    /**
     * Checks a secret that someone entered.
     *
     * @param field the field that the secret was entered in, for the answer
     * @param whenEmpty what to answer when there is nothing in it
     * @return the secret, as it was entered
     * @throws InvalidInputException if it cannot be a secret. The message does not repeat it.
     */
    public static String checked(String field, String secret, String whenEmpty) {
        if (secret == null || secret.isEmpty()) {
            throw new InvalidInputException(field, whenEmpty);
        }
        if (!secret.strip().equals(secret)
                || secret.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidInputException(
                    field,
                    "The secret cannot start or end with a space, and it cannot have line breaks or"
                            + " other control characters.");
        }
        if (secret.codePointCount(0, secret.length()) > MAX) {
            throw new InvalidInputException(
                    field, "The secret can have up to %d characters.".formatted(MAX));
        }
        return secret;
    }

    /**
     * The end of a secret, to recognize it by: its last {@value #SHOWN} characters.
     *
     * @return the end, or {@code null} for a secret of fewer than {@value #SHORTEST_THAT_SHOWS}
     *     characters, of which that would be too large a part
     */
    public static String hintOf(String secret) {
        int length = secret.codePointCount(0, secret.length());
        if (length < SHORTEST_THAT_SHOWS) {
            return null;
        }
        return secret.substring(secret.offsetByCodePoints(0, length - SHOWN));
    }
}
