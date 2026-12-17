package org.postfly.common;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The parameters in the query string of a request, for a URL that narrows a list by them. They are
 * read as the fields of a body are ({@link JsonFields}):
 *
 * <ul>
 *   <li>A parameter that the URL does not take is refused. A request that misspells one must not be
 *       answered with a list that looks as if it had been narrowed.
 *   <li>A parameter can be there once.
 *   <li>A value that cannot be what the parameter is for is refused, an empty one too.
 * </ul>
 */
public final class QueryParams {

    /** What a URL that takes no parameters answers a request that has one. */
    static final String NO_PARAMETERS_MESSAGE = "This URL takes no parameters.";

    private final Map<String, String> values;

    private QueryParams(Map<String, String> values) {
        this.values = values;
    }

    /**
     * @param taken the names of the parameters that the URL takes
     * @throws InvalidInputException if the request has a parameter that the URL does not take, or
     *     one of them more than once
     */
    public static QueryParams of(HttpServletRequest request, Set<String> taken) {
        Map<String, String> values = new HashMap<>();
        for (Map.Entry<String, String[]> parameter : request.getParameterMap().entrySet()) {
            String name = parameter.getKey();
            if (!taken.contains(name)) {
                throw new InvalidInputException(
                        JsonFields.plainName(name),
                        "The request has a parameter that this URL does not take. It takes: %s."
                                .formatted(String.join(", ", new TreeSet<>(taken))));
            }
            if (parameter.getValue().length != 1) {
                throw new InvalidInputException(
                        name, "The request can have %s once.".formatted(name));
            }
            // A name without a value is a parameter with an empty one, and not a missing one.
            String value = parameter.getValue()[0];
            values.put(name, value == null ? "" : value);
        }
        return new QueryParams(values);
    }

    /**
     * For a URL that takes no parameters: a request that has one is refused, so that it is not
     * answered as if the parameter had counted. {@link ApiParametersInterceptor} asks this for
     * every handler that declares none, so no handler asks it itself.
     *
     * @throws InvalidInputException if the request has a parameter
     */
    static void takesNone(HttpServletRequest request) {
        TreeSet<String> names = new TreeSet<>(request.getParameterMap().keySet());
        if (!names.isEmpty()) {
            // The first of them by the alphabet, so that the same request gets the same answer.
            throw new InvalidInputException(
                    JsonFields.plainName(names.first()), NO_PARAMETERS_MESSAGE);
        }
    }

    /** Whether the request has the parameter. */
    public boolean has(String name) {
        return values.containsKey(name);
    }

    /**
     * @param maxLength how many characters the text can have
     * @return the text without the spaces around it, or {@code null} if the request does not have
     *     the parameter
     * @throws InvalidInputException if the text is empty or too long, or if it has a NUL character.
     *     PostgreSQL keeps no text with one, and fails when it is asked for one.
     */
    public String text(String name, int maxLength) {
        String value = values.get(name);
        if (value == null) {
            return null;
        }
        if (value.indexOf('\u0000') >= 0) {
            throw new InvalidInputException(
                    name, "The value of %s cannot have a NUL character.".formatted(name));
        }
        String text = value.strip();
        if (text.isEmpty()) {
            throw new InvalidInputException(
                    name, "The value of %s cannot be empty.".formatted(name));
        }
        if (text.codePointCount(0, text.length()) > maxLength) {
            throw new InvalidInputException(
                    name,
                    "The value of %s can have up to %d characters.".formatted(name, maxLength));
        }
        return text;
    }

    /**
     * @return the id, or {@code null} if the request does not have the parameter
     * @throws InvalidInputException if the value is not an id. A list of everything would look like
     *     an answer to the question that was asked.
     */
    public UUID id(String name) {
        String value = values.get(name);
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException(name, "The value of %s must be an id.".formatted(name));
        }
    }

    /**
     * A moment, written as ISO 8601 has it with its time zone: {@code 2026-01-31T12:00:00Z} or
     * {@code 2026-01-31T13:00:00+01:00}.
     *
     * @return the moment, or {@code null} if the request does not have the parameter
     * @throws InvalidInputException if the value is not a time with its time zone
     */
    public Instant time(String name) {
        String value = values.get(name);
        if (value == null) {
            return null;
        }
        // A plus sign in a query string stands for a space, unless it is written as %2B. A time
        // has no space in it, so a space here was the sign of the time zone.
        return ApiTimes.parse(value.replace(' ', '+'))
                .orElseThrow(
                        () -> new InvalidInputException(name, ApiTimes.MESSAGE.formatted(name)));
    }

    /**
     * @param min the smallest number that the parameter takes
     * @param max the largest one
     * @return the number, or {@code null} if the request does not have the parameter
     * @throws InvalidInputException if the value is no whole number, or one that is smaller or
     *     larger than the parameter takes
     */
    public Integer wholeNumber(String name, int min, int max) {
        String value = values.get(name);
        if (value == null) {
            return null;
        }
        // Digits only: not the signs, spaces and other digits that Integer.parseInt would take.
        if (value.matches("[0-9]{1,9}")) {
            int number = Integer.parseInt(value);
            if (number >= min && number <= max) {
                return number;
            }
        }
        throw new InvalidInputException(
                name,
                "The value of %s must be a whole number from %d to %d.".formatted(name, min, max));
    }

    /**
     * @return the value as it was sent, or {@code null} if the request does not have the parameter
     */
    public String raw(String name) {
        return values.get(name);
    }

    /** The names only. A value can be something that someone searches for. */
    @Override
    public String toString() {
        return "QueryParams" + new TreeSet<>(values.keySet());
    }
}
