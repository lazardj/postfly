package org.postfly.common;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The fields of the JSON object that a request sent, for a URL that reads them one by one. Reading
 * them into a record would lose three things:
 *
 * <ul>
 *   <li>A field that the URL does not take is refused. A request that misspells a field must not be
 *       answered as if it had done what it asked for.
 *   <li>A field that was left out is told from one that was sent as {@code null}. A request that
 *       changes something leaves out what stays, and sends {@code null} for what goes.
 *   <li>A value of the wrong kind is refused as input of its field. Nothing is turned into the kind
 *       that was expected, as a number into text.
 * </ul>
 */
public final class JsonFields {

    static final String NO_OBJECT_MESSAGE = "The request body must be a JSON object.";

    /** What a URL that takes no fields answers to a request that sends some. */
    public static final String NO_FIELDS_MESSAGE = "This URL takes no fields.";

    /** A name that is safe to repeat in an answer: short, and of plain characters only. */
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private final JsonNode fields;

    private JsonFields(JsonNode fields) {
        this.fields = fields;
    }

    /**
     * @param body what the request sent
     * @param taken the names of the fields that the URL takes
     * @throws ApiException if the body is no JSON object
     * @throws InvalidInputException if the body has a field that the URL does not take
     */
    public static JsonFields of(JsonNode body, Set<String> taken) {
        if (body == null || !body.isObject()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, ApiError.INVALID_BODY, NO_OBJECT_MESSAGE);
        }
        for (String name : body.propertyNames()) {
            if (!taken.contains(name)) {
                throw notTaken(name, taken);
            }
        }
        return new JsonFields(body);
    }

    /**
     * What a request is answered that has a field which its URL does not take.
     *
     * @param name the name of the field, as the request has it
     * @param taken the names of the fields that the URL takes
     */
    static InvalidInputException notTaken(String name, Collection<String> taken) {
        return new InvalidInputException(
                plainName(name),
                "The request has a field that this URL does not take. It takes: %s."
                        .formatted(String.join(", ", new TreeSet<>(taken))));
    }

    /**
     * For a URL that can be asked without naming a field. A request without a body says the same as
     * one with an empty object, and so does one whose body is {@code null}.
     *
     * @param body what the request sent, or {@code null} if it sent nothing
     * @param taken the names of the fields that the URL takes
     * @throws ApiException if there is a body and it is no JSON object
     * @throws InvalidInputException if the body has a field that the URL does not take
     */
    public static JsonFields ofOptional(JsonNode body, Set<String> taken) {
        return of(
                body == null || body.isNull() ? JsonNodeFactory.instance.objectNode() : body,
                taken);
    }

    /**
     * A name that a request sent, if it is safe to repeat in an answer: short, and of plain
     * characters only. A request can call a field anything, and as long as it likes.
     *
     * @return the name, or {@code null} if it is not one to repeat
     */
    public static String plainName(String name) {
        return name != null && PLAIN_NAME.matcher(name).matches() ? name : null;
    }

    /**
     * For a URL that takes no fields. A request without a body is what it expects, and one with an
     * empty object or with {@code null} says the same.
     *
     * @param body what the request sent, or {@code null} if it sent nothing
     * @param message what to answer a request that sent something
     * @throws InvalidInputException if the body has anything in it
     */
    public static void takesNone(JsonNode body, String message) {
        if (body != null && !body.isNull() && !(body.isObject() && body.isEmpty())) {
            throw new InvalidInputException(null, message);
        }
    }

    /** The same fields, without those that were sent as {@code null}. */
    public JsonFields withoutNulls() {
        ObjectNode kept = JsonNodeFactory.instance.objectNode();
        for (Map.Entry<String, JsonNode> field : fields.properties()) {
            if (!field.getValue().isNull()) {
                kept.set(field.getKey(), field.getValue());
            }
        }
        return new JsonFields(kept);
    }

    /** The names of the fields that the request named, in the order of the alphabet. */
    public SortedSet<String> names() {
        return new TreeSet<>(fields.propertyNames());
    }

    /** Whether the request named the field, with a value or with {@code null}. */
    public boolean has(String field) {
        return fields.has(field);
    }

    /**
     * @return the text of the field, or {@code null} if the field was left out or sent as {@code
     *     null}
     * @throws InvalidInputException if the field has a value that is not text
     */
    public String text(String field) {
        JsonNode value = valueOf(field);
        if (value == null) {
            return null;
        }
        if (!value.isString()) {
            throw new InvalidInputException(
                    field, "The value of %s must be text.".formatted(field));
        }
        return value.stringValue();
    }

    /**
     * @return the value of the field, or {@code null} if the field was left out or sent as {@code
     *     null}
     * @throws InvalidInputException if the field has a value that is neither true nor false
     */
    public Boolean truth(String field) {
        JsonNode value = valueOf(field);
        if (value == null) {
            return null;
        }
        if (!value.isBoolean()) {
            throw new InvalidInputException(
                    field, "The value of %s must be true or false.".formatted(field));
        }
        return value.booleanValue();
    }

    /**
     * A number is taken as it is written: {@code 5} and {@code 5.0} are the whole number five, the
     * text {@code "5"} is not a number.
     *
     * @param min the smallest number that the field takes
     * @param max the largest one
     * @return the number of the field, or {@code null} if the field was left out or sent as {@code
     *     null}
     * @throws InvalidInputException if the field has a value that is no whole number, or one that
     *     is smaller or larger than the field takes
     */
    public Integer wholeNumber(String field, int min, int max) {
        JsonNode value = valueOf(field);
        if (value == null) {
            return null;
        }
        // Not for text, not for a number with a part after the point, and not for one that is
        // too large to be an int.
        if (value.canConvertToInt()) {
            int number = value.asInt();
            if (number >= min && number <= max) {
                return number;
            }
        }
        throw new InvalidInputException(
                field,
                "The value of %s must be a whole number from %d to %d.".formatted(field, min, max));
    }

    /**
     * A moment, written as text the way ISO 8601 has it with its time zone: {@code
     * "2026-01-31T12:00:00Z"} or {@code "2026-01-31T13:00:00+01:00"}.
     *
     * @return the moment of the field, or {@code null} if the field was left out or sent as {@code
     *     null}
     * @throws InvalidInputException if the field has a value that is not a time with its time zone
     */
    public Instant time(String field) {
        JsonNode value = valueOf(field);
        if (value == null) {
            return null;
        }
        return Optional.of(value)
                .filter(JsonNode::isString)
                .flatMap(text -> ApiTimes.parse(text.stringValue()))
                .orElseThrow(
                        () -> new InvalidInputException(field, ApiTimes.MESSAGE.formatted(field)));
    }

    /**
     * @return the JSON object of the field, or {@code null} if the field was left out or sent as
     *     {@code null}
     * @throws InvalidInputException if the field has a value that is no JSON object
     */
    public JsonNode object(String field) {
        JsonNode value = valueOf(field);
        if (value == null) {
            return null;
        }
        if (!value.isObject()) {
            throw new InvalidInputException(
                    field, "The value of %s must be a JSON object.".formatted(field));
        }
        return value;
    }

    /**
     * @return the JSON list of the field, or {@code null} if the field was left out or sent as
     *     {@code null}
     * @throws InvalidInputException if the field has a value that is no JSON list
     */
    public JsonNode list(String field) {
        JsonNode value = valueOf(field);
        if (value == null) {
            return null;
        }
        if (!value.isArray()) {
            throw new InvalidInputException(
                    field, "The value of %s must be a list.".formatted(field));
        }
        return value;
    }

    private JsonNode valueOf(String field) {
        JsonNode value = fields.get(field);
        return value == null || value.isNull() ? null : value;
    }

    /** The names only. The values can be secrets. */
    @Override
    public String toString() {
        return "JsonFields" + names();
    }
}
