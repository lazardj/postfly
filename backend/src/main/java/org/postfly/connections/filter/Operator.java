package org.postfly.connections.filter;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** What a rule does with the value it looks at. */
enum Operator {
    EQ,
    NEQ,
    IN,
    CONTAINS,
    EXISTS,
    GT,
    GTE,
    LT,
    LTE;

    /** Longer text in a header is not read as a number. */
    private static final int MAX_NUMBER_LENGTH = 64;

    private static final String NAMES =
            Arrays.stream(values()).map(Operator::jsonName).collect(Collectors.joining(", "));

    /** The operator's name in a rule, for example {@code gte}. */
    String jsonName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * @throws IllegalArgumentException if the node does not name an operator
     */
    static Operator parse(JsonNode node) {
        if (node != null && node.isString()) {
            for (Operator operator : values()) {
                if (operator.jsonName().equals(node.stringValue())) {
                    return operator;
                }
            }
        }
        throw new IllegalArgumentException("\"op\" must be one of " + NAMES);
    }

    /**
     * Checks the rule's value when the rule is saved, so that a rule that could never match is
     * refused instead of silently filtering everything.
     *
     * @param value the rule's value, or {@code null} if the rule has none
     * @param forHeader whether the rule looks at a header, whose value is always text
     * @throws IllegalArgumentException if the operator cannot work with the value
     */
    void checkValue(JsonNode value, boolean forHeader) {
        if (this == EXISTS) {
            if (value != null && !value.isBoolean()) {
                throw new IllegalArgumentException("\"value\" must be true or false for exists");
            }
            return;
        }
        if (value == null) {
            throw new IllegalArgumentException("\"value\" is missing");
        }
        switch (this) {
            case EQ, NEQ, CONTAINS -> checkComparable(value, forHeader, "\"value\"");
            case IN -> {
                if (!value.isArray() || value.isEmpty()) {
                    throw new IllegalArgumentException(
                            "\"value\" must be a list with at least one entry for in");
                }
                for (JsonNode entry : value) {
                    checkComparable(entry, forHeader, "every entry of \"value\"");
                }
            }
            default -> {
                if (!value.isNumber()) {
                    throw new IllegalArgumentException(
                            "\"value\" must be a number for " + jsonName());
                }
            }
        }
    }

    /**
     * @param actual the value the rule looks at, or {@code null} if the webhook has nothing there
     * @param value the rule's value, or {@code null} if the rule has none
     * @param forHeader whether the rule looks at a header, whose value is always text
     */
    boolean test(JsonNode actual, JsonNode value, boolean forHeader) {
        return switch (this) {
            case EXISTS -> (actual != null) == (value == null || value.booleanValue());
            case EQ -> actual != null && same(actual, value);
            case NEQ -> actual == null || !same(actual, value);
            case IN -> actual != null && anySame(value, actual);
            case CONTAINS -> actual != null && contains(actual, value);
            case GT, GTE, LT, LTE -> {
                BigDecimal number = number(actual, forHeader);
                yield number != null && compares(number.compareTo(value.decimalValue()));
            }
        };
    }

    private boolean compares(int comparison) {
        return switch (this) {
            case GT -> comparison > 0;
            case GTE -> comparison >= 0;
            case LT -> comparison < 0;
            case LTE -> comparison <= 0;
            default -> throw new IllegalStateException(this + " does not compare numbers");
        };
    }

    private static void checkComparable(JsonNode value, boolean forHeader, String what) {
        if (forHeader && !value.isString()) {
            throw new IllegalArgumentException(
                    what + " must be a string when the rule is about a header");
        }
        if (value.isContainer()) {
            throw new IllegalArgumentException(
                    what + " must be a string, a number, true, false or null");
        }
    }

    /**
     * Whether two values are the same. Numbers are compared by their value, so 1000 and 1000.0 are
     * the same. Values of different types never are, so 1000 and "1000" are not.
     */
    private static boolean same(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        if (a.isString() && b.isString()) {
            return a.stringValue().equals(b.stringValue());
        }
        if (a.isBoolean() && b.isBoolean()) {
            return a.booleanValue() == b.booleanValue();
        }
        return a.isNull() && b.isNull();
    }

    private static boolean anySame(JsonNode list, JsonNode value) {
        for (JsonNode entry : list) {
            if (same(entry, value)) {
                return true;
            }
        }
        return false;
    }

    /** Text contains text as a part of it. A list contains a value as one of its entries. */
    private static boolean contains(JsonNode actual, JsonNode value) {
        if (actual.isString()) {
            return value.isString() && actual.stringValue().contains(value.stringValue());
        }
        return actual.isArray() && anySame(actual, value);
    }

    /**
     * The value as a number, or {@code null} if it is none. In a body only a JSON number is one:
     * "1000" in quotes is text. A header is always text, so there the text is read as a number.
     */
    private static BigDecimal number(JsonNode actual, boolean forHeader) {
        if (actual == null) {
            return null;
        }
        if (actual.isNumber()) {
            return actual.decimalValue();
        }
        if (forHeader && actual.isString()) {
            String text = actual.stringValue().strip();
            if (text.isEmpty() || text.length() > MAX_NUMBER_LENGTH) {
                return null;
            }
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
