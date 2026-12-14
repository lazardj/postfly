package org.postfly.auth;

import org.postfly.common.InvalidInputException;

/**
 * What a new password must be like. There is a shortest and a longest length, and no rule about
 * which characters it must have: length is what makes a password hard to guess.
 */
final class PasswordRules {

    /** The name of the field in the API. */
    static final String FIELD = "password";

    static final int MIN_LENGTH = 12;

    /** A limit, so that nobody can make Postfly hash a megabyte. A passphrase fits easily. */
    static final int MAX_LENGTH = 128;

    private PasswordRules() {}

    /**
     * @throws InvalidInputException if the password cannot be used. Its message never repeats the
     *     password.
     */
    static void check(String password) {
        if (password == null || password.isEmpty()) {
            throw new InvalidInputException(FIELD, "Enter a password.");
        }
        // Counted as a person counts them: an emoji is one character, not two.
        int length = password.codePointCount(0, password.length());
        if (length < MIN_LENGTH) {
            throw new InvalidInputException(
                    FIELD,
                    "The password is too short. It needs at least %d characters."
                            .formatted(MIN_LENGTH));
        }
        if (length > MAX_LENGTH) {
            throw new InvalidInputException(
                    FIELD,
                    "The password is too long. It can have up to %d characters."
                            .formatted(MAX_LENGTH));
        }
        // A line break at the end is what a password gets when it is copied from a file
        // carelessly. Nobody could type that password into the sign-in form.
        if (password.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidInputException(
                    FIELD,
                    "The password has a line break or another character that cannot be typed.");
        }
    }
}
