package org.postfly.auth;

import java.util.Locale;
import java.util.regex.Pattern;
import org.postfly.common.InvalidInputException;

/**
 * The email address that a user signs in with.
 *
 * <p>Postfly sends no email, so the address is only a name to sign in with. The check is therefore
 * a loose one: something, an at sign, something, and nothing in it that cannot be typed. An address
 * without a dot, like {@code admin@localhost}, is fine.
 */
final class EmailAddress {

    /** The name of the field in the API. */
    static final String FIELD = "email";

    /** The longest address that a mail server accepts. */
    static final int MAX_LENGTH = 254;

    private static final Pattern SHAPE =
            Pattern.compile(
                    "[^\\s\\p{Cntrl}@]+@[^\\s\\p{Cntrl}@]+", Pattern.UNICODE_CHARACTER_CLASS);

    private EmailAddress() {}

    /**
     * The address as Postfly stores and compares it: without the spaces around it and in lower
     * case, so that {@code Ana@Example.test} and {@code ana@example.test} are the same user.
     *
     * @throws InvalidInputException if this is not an email address
     */
    static String normalize(String input) {
        String address = input == null ? "" : input.strip().toLowerCase(Locale.ROOT);
        if (address.isEmpty()) {
            throw new InvalidInputException(FIELD, "Enter an email address.");
        }
        if (address.length() > MAX_LENGTH) {
            throw new InvalidInputException(
                    FIELD,
                    "The email address is too long. It can have up to %d characters."
                            .formatted(MAX_LENGTH));
        }
        if (!SHAPE.matcher(address).matches()) {
            throw new InvalidInputException(FIELD, "This is not an email address.");
        }
        return address;
    }
}
