package org.postfly.openapi;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Holds a JSON value against a schema of the OpenAPI document, and says where it does not fit.
 *
 * <p>It knows the part of JSON Schema that the document uses and nothing else. A schema with a
 * keyword that is not checked here is refused, so that the document cannot say something that no
 * test holds it to.
 */
final class SchemaCheck {

    /** Keywords that say something to a reader and nothing about a value. */
    private static final Set<String> NOT_ABOUT_VALUES = Set.of("description", "default");

    private static final String REFERENCE = "#/components/schemas/";
    private static final BigDecimal INT_MIN = BigDecimal.valueOf(Integer.MIN_VALUE);
    private static final BigDecimal INT_MAX = BigDecimal.valueOf(Integer.MAX_VALUE);
    private static final BigDecimal LONG_MIN = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal LONG_MAX = BigDecimal.valueOf(Long.MAX_VALUE);

    private final JsonNode document;

    /**
     * @param document the OpenAPI document, for the schemas that a schema names
     */
    SchemaCheck(JsonNode document) {
        this.document = document;
    }

    /**
     * @return what does not fit, each with the place of the value it is about. Empty if the value
     *     fits the schema.
     * @throws IllegalArgumentException if the schema has something that this class cannot check
     */
    List<String> problems(JsonNode schema, JsonNode value) {
        List<String> problems = new ArrayList<>();
        check("$", schema, value, problems);
        return problems;
    }

    /** The schema that the document has under a name. */
    JsonNode named(String name) {
        JsonNode schema = document.path("components").path("schemas").get(name);
        if (schema == null) {
            throw new IllegalArgumentException("The document has no schema with the name " + name);
        }
        return schema;
    }

    private void check(String place, JsonNode schema, JsonNode value, List<String> problems) {
        if (!schema.isObject()) {
            throw new IllegalArgumentException("A schema must be a JSON object, at " + place);
        }
        for (Map.Entry<String, JsonNode> keyword : schema.properties()) {
            JsonNode says = keyword.getValue();
            switch (keyword.getKey()) {
                case "$ref" -> check(place, named(nameOf(says)), value, problems);
                case "type" -> checkType(place, says, value, problems);
                case "enum" -> checkEnum(place, says, value, problems);
                case "oneOf" -> checkOneOf(place, says, value, problems);
                case "format" -> checkFormat(place, says.stringValue(), value, problems);
                case "minimum" -> {
                    if (value.isNumber()
                            && value.decimalValue().compareTo(says.decimalValue()) < 0) {
                        problems.add(place + ": is less than " + says);
                    }
                }
                case "maximum" -> {
                    if (value.isNumber()
                            && value.decimalValue().compareTo(says.decimalValue()) > 0) {
                        problems.add(place + ": is more than " + says);
                    }
                }
                case "items" -> {
                    if (value.isArray()) {
                        for (int i = 0; i < value.size(); i++) {
                            check(place + "[" + i + "]", says, value.get(i), problems);
                        }
                    }
                }
                case "required" -> {
                    if (value.isObject()) {
                        for (JsonNode name : says) {
                            if (!value.has(name.stringValue())) {
                                problems.add(place + ": has no " + name.stringValue());
                            }
                        }
                    }
                }
                case "properties" -> {
                    if (value.isObject()) {
                        for (Map.Entry<String, JsonNode> field : says.properties()) {
                            JsonNode fieldValue = value.get(field.getKey());
                            if (fieldValue != null) {
                                check(
                                        place + "." + field.getKey(),
                                        field.getValue(),
                                        fieldValue,
                                        problems);
                            }
                        }
                    }
                }
                case "additionalProperties" -> {
                    if (value.isObject()) {
                        checkOtherFields(place, schema, says, value, problems);
                    }
                }
                default -> {
                    if (!NOT_ABOUT_VALUES.contains(keyword.getKey())) {
                        throw new IllegalArgumentException(
                                "SchemaCheck does not know the keyword %s, at %s"
                                        .formatted(keyword.getKey(), place));
                    }
                }
            }
        }
    }

    private static String nameOf(JsonNode reference) {
        String text = reference.stringValue();
        if (!text.startsWith(REFERENCE)) {
            throw new IllegalArgumentException(
                    "A schema is named by " + REFERENCE + ", not " + text);
        }
        return text.substring(REFERENCE.length());
    }

    private static void checkType(
            String place, JsonNode types, JsonNode value, List<String> problems) {
        List<String> allowed = new ArrayList<>();
        if (types.isArray()) {
            types.forEach(type -> allowed.add(type.stringValue()));
        } else {
            allowed.add(types.stringValue());
        }
        for (String type : allowed) {
            if (is(type, value)) {
                return;
            }
        }
        problems.add(
                "%s: is %s and not %s"
                        .formatted(place, kindOf(value), String.join(" or ", allowed)));
    }

    private static boolean is(String type, JsonNode value) {
        return switch (type) {
            case "null" -> value.isNull();
            case "string" -> value.isString();
            case "boolean" -> value.isBoolean();
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "number" -> value.isNumber();
            // As JSON Schema has it: 5.0 is an integer, and 5.5 is not.
            case "integer" ->
                    value.isNumber() && value.decimalValue().stripTrailingZeros().scale() <= 0;
            default ->
                    throw new IllegalArgumentException(
                            "SchemaCheck does not know the type " + type);
        };
    }

    private static String kindOf(JsonNode value) {
        if (value.isNull()) {
            return "null";
        }
        if (value.isString()) {
            return "a string";
        }
        if (value.isBoolean()) {
            return "a boolean";
        }
        if (value.isNumber()) {
            return "a number";
        }
        return value.isArray() ? "an array" : "an object";
    }

    private static void checkEnum(
            String place, JsonNode allowed, JsonNode value, List<String> problems) {
        for (JsonNode one : allowed) {
            if (one.equals(value)) {
                return;
            }
        }
        problems.add(place + ": is " + value + " and not one of " + allowed);
    }

    private void checkOneOf(
            String place, JsonNode alternatives, JsonNode value, List<String> problems) {
        int fitting = 0;
        for (JsonNode alternative : alternatives) {
            List<String> ofThisOne = new ArrayList<>();
            check(place, alternative, value, ofThisOne);
            if (ofThisOne.isEmpty()) {
                fitting++;
            }
        }
        if (fitting != 1) {
            problems.add(
                    "%s: fits %d of the %d alternatives and not exactly one"
                            .formatted(place, fitting, alternatives.size()));
        }
    }

    private static void checkFormat(
            String place, String format, JsonNode value, List<String> problems) {
        switch (format) {
            case "uuid" -> {
                if (value.isString() && !isUuid(value.stringValue())) {
                    problems.add(place + ": is not a UUID");
                }
            }
            case "date-time" -> {
                if (value.isString() && !isTime(value.stringValue())) {
                    problems.add(place + ": is not a time with its time zone");
                }
            }
            case "int32" -> checkRange(place, value, INT_MIN, INT_MAX, problems);
            case "int64" -> checkRange(place, value, LONG_MIN, LONG_MAX, problems);
            // Bytes, which are not JSON. Nothing holds them against a schema.
            case "binary" -> {}
            default ->
                    throw new IllegalArgumentException(
                            "SchemaCheck does not know the format %s, at %s"
                                    .formatted(format, place));
        }
    }

    private static boolean isUuid(String text) {
        try {
            // UUID.fromString takes shorter forms as well, such as "1-1-1-1-1".
            return UUID.fromString(text).toString().equalsIgnoreCase(text);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isTime(String text) {
        try {
            OffsetDateTime.parse(text);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static void checkRange(
            String place, JsonNode value, BigDecimal min, BigDecimal max, List<String> problems) {
        if (value.isNumber()
                && (value.decimalValue().compareTo(min) < 0
                        || value.decimalValue().compareTo(max) > 0)) {
            problems.add(place + ": is too large or too small for its format");
        }
    }

    private void checkOtherFields(
            String place, JsonNode schema, JsonNode says, JsonNode value, List<String> problems) {
        JsonNode known = schema.path("properties");
        for (Map.Entry<String, JsonNode> field : value.properties()) {
            if (known.has(field.getKey())) {
                continue;
            }
            if (says.isBoolean()) {
                if (!says.booleanValue()) {
                    problems.add(
                            place + ": has the field " + field.getKey() + ", which is not one");
                }
            } else {
                check(place + "." + field.getKey(), says, field.getValue(), problems);
            }
        }
    }
}
