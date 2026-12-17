package org.postfly.common;

/**
 * The rule for the name that a person gives something, such as a source or an API key: text of up
 * to {@value #MAX} characters, on one line.
 */
public final class Names {

    public static final int MAX = 100;

    private Names() {}

    /**
     * @param field the field that holds the name, as the API calls it
     * @param name the name as it was entered. It may be {@code null}.
     * @param whenMissing what to say when there is no name, for example {@code Give the source a
     *     name.}
     * @return the name without the spaces around it
     * @throws InvalidInputException if the name cannot be used
     */
    public static String checked(String field, String name, String whenMissing) {
        String stripped = name == null ? "" : name.strip();
        if (stripped.isEmpty()) {
            throw new InvalidInputException(field, whenMissing);
        }
        if (stripped.codePointCount(0, stripped.length()) > MAX) {
            throw new InvalidInputException(
                    field, "The name can have up to %d characters.".formatted(MAX));
        }
        if (stripped.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidInputException(
                    field, "The name cannot have line breaks or other control characters.");
        }
        return stripped;
    }

    /**
     * For something that can be without a name, such as a connection.
     *
     * @param name the name as it was entered. It may be {@code null}.
     * @return the name without the spaces around it, or {@code null} if nothing was entered
     * @throws InvalidInputException if the name cannot be used
     */
    public static String optional(String field, String name) {
        return name == null || name.isBlank() ? null : checked(field, name, "");
    }
}
