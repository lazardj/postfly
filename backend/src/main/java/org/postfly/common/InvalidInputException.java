package org.postfly.common;

/**
 * A value that someone entered cannot be used. The message is written for that person: it says what
 * is wrong, and it is safe to show.
 */
public class InvalidInputException extends RuntimeException {

    private final String field;

    /**
     * @param field the name of the field that is wrong, as the API calls it, or {@code null} if the
     *     problem is not in one field
     */
    public InvalidInputException(String field, String message) {
        super(message);
        this.field = field;
    }

    /** The name of the field that is wrong, as the API calls it, or {@code null}. */
    public String field() {
        return field;
    }
}
