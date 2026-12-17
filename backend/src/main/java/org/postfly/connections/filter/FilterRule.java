package org.postfly.connections.filter;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.JsonPathException;
import com.jayway.jsonpath.spi.json.Jackson3JsonNodeJsonProvider;
import com.jayway.jsonpath.spi.mapper.Jackson3MappingProvider;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.postfly.common.JsonFields;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.StringNode;

/**
 * One condition on a webhook: a place to look at, an operator and, for most operators, a value.
 *
 * @param value the rule's value, or {@code null} if the rule has none
 */
record FilterRule(Target target, Operator operator, JsonNode value) {

    static final String PATH = "path";
    static final String HEADER = "header";
    static final String OP = "op";
    static final String VALUE = "value";

    static final Set<String> FIELDS = Set.of(PATH, HEADER, OP, VALUE);

    /**
     * @throws IllegalArgumentException if the node is not a usable rule. The message says why,
     *     without a full stop at its end.
     */
    static FilterRule parse(JsonNode node) {
        if (!node.isObject()) {
            throw new IllegalArgumentException("must be a JSON object");
        }
        for (String field : node.propertyNames()) {
            if (!FIELDS.contains(field)) {
                String shown = JsonFields.plainName(field);
                throw new IllegalArgumentException(
                        (shown == null ? "unknown field" : "unknown field \"" + shown + "\"")
                                + ". A rule has \"path\" or \"header\", \"op\" and \"value\"");
            }
        }
        JsonNode path = node.get(PATH);
        JsonNode header = node.get(HEADER);
        if (path == null && header == null) {
            throw new IllegalArgumentException("needs either \"path\" or \"header\"");
        }
        if (path != null && header != null) {
            throw new IllegalArgumentException("cannot have both \"path\" and \"header\"");
        }
        Target target =
                path != null
                        ? BodyPath.parse(text(path, PATH))
                        : HeaderName.parse(text(header, HEADER));
        Operator operator = Operator.parse(node.get(OP));
        JsonNode value = node.get(VALUE);
        operator.checkValue(value, target instanceof HeaderName);
        return new FilterRule(target, operator, value);
    }

    boolean matches(FilterSubject subject) {
        return switch (target) {
            case BodyPath path -> {
                Optional<JsonNode> json = subject.json();
                // A body that is not JSON has no paths, so no rule about a path matches it.
                yield json.isPresent() && operator.test(path.read(json.get()), value, false);
            }
            case HeaderName header ->
                    operator.test(
                            subject.header(header.name()).map(StringNode::valueOf).orElse(null),
                            value,
                            true);
        };
    }

    private static String text(JsonNode node, String field) {
        if (!node.isString()) {
            throw new IllegalArgumentException("\"" + field + "\" must be a string");
        }
        return node.stringValue();
    }

    /** The place in a webhook that a rule looks at. */
    sealed interface Target permits BodyPath, HeaderName {}

    /**
     * A JSONPath into the body that selects one value: property names and list positions only.
     *
     * @param text the path as it was written
     */
    record BodyPath(String text, JsonPath compiled) implements Target {

        static final int MAX_LENGTH = 500;

        /**
         * The paths that are accepted: {@code $}, then any number of {@code .name}, {@code
         * ['name']}, {@code ["name"]} and {@code [0]}. The library itself reads more than that, for
         * example {@code $.a[} as a property called "a[", which would hide a typing mistake.
         */
        private static final Pattern NAMES_AND_POSITIONS =
                Pattern.compile(
                        "\\$(?:\\.[\\p{L}_][\\p{L}\\p{N}_-]*"
                                + "|\\[(?:'(?:[^'\\\\]|\\\\.)*'"
                                + "|\"(?:[^\"\\\\]|\\\\.)*\"|-?\\d+)])*");

        private static final Configuration JSON_PATH =
                Configuration.builder()
                        .jsonProvider(new ListBoundsProvider())
                        .mappingProvider(new Jackson3MappingProvider(JsonMapper.shared()))
                        .build();

        static BodyPath parse(String text) {
            if (!text.startsWith("$")) {
                throw new IllegalArgumentException("\"path\" must start with $");
            }
            if (text.length() > MAX_LENGTH) {
                throw new IllegalArgumentException(
                        "\"path\" is longer than " + MAX_LENGTH + " characters");
            }
            JsonPath compiled;
            try {
                compiled = JsonPath.compile(text);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("\"path\" is not a valid JSONPath");
            }
            if (!compiled.isDefinite() || !NAMES_AND_POSITIONS.matcher(text).matches()) {
                throw new IllegalArgumentException(
                        "\"path\" must select a single value by property names and list"
                                + " positions, such as $.data.items[0].name. Wildcards, filters,"
                                + " slices and functions are not supported");
            }
            return new BodyPath(text, compiled);
        }

        /** The value at the path, or {@code null} if the document has nothing there. */
        JsonNode read(JsonNode document) {
            try {
                Object value = compiled.read(document, JSON_PATH);
                return value instanceof JsonNode node ? node : null;
            } catch (JsonPathException e) {
                return null;
            }
        }
    }

    /**
     * A request header.
     *
     * @param name the header's name. Its case does not matter.
     */
    record HeaderName(String name) implements Target {

        /** The characters that HTTP allows in a header name. */
        private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

        static HeaderName parse(String text) {
            if (!TOKEN.matcher(text).matches()) {
                throw new IllegalArgumentException("\"header\" is not a valid header name");
            }
            return new HeaderName(text);
        }
    }

    /**
     * The library answers a position outside a list with null. This provider says that there is
     * nothing at such a position, so that "missing" and "null" stay two different things.
     */
    private static final class ListBoundsProvider extends Jackson3JsonNodeJsonProvider {

        ListBoundsProvider() {
            super(JsonMapper.shared());
        }

        @Override
        public Object getArrayIndex(Object list, int index) {
            if (index < 0 || index >= length(list)) {
                throw new IndexOutOfBoundsException(index);
            }
            return super.getArrayIndex(list, index);
        }
    }
}
