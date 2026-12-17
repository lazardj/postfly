package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The check that holds a value against a schema. Every other test of the API leans on it, so it
 * must not let a value through that does not fit.
 */
class SchemaCheckTests {

    private static final String DOCUMENT =
            """
            {"components": {"schemas": {
              "Word": {"type": "string", "enum": ["a", "b"]},
              "Pair": {"type": "object", "additionalProperties": false, "required": ["left"],
                       "properties": {"left": {"$ref": "#/components/schemas/Word"},
                                      "right": {"type": ["integer", "null"]}}}
            }}}
            """;

    private final JsonMapper json = JsonMapper.builder().build();
    private final SchemaCheck check = new SchemaCheck(json.readTree(DOCUMENT));

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    {"type": "string"}                    | "a"
                    {"type": "string"}                    | ""
                    {"type": "boolean"}                   | false
                    {"type": "null"}                      | null
                    {"type": "number"}                    | 0.5
                    {"type": "number"}                    | 5
                    {"type": "integer"}                   | 5
                    {"type": "integer"}                   | 5.0
                    {"type": "integer"}                   | -5
                    {"type": "integer"}                   | 1e3
                    {"type": "array"}                     | []
                    {"type": "object"}                    | {}
                    {"type": ["string", "null"]}          | "a"
                    {"type": ["string", "null"]}          | null
                    {}                                    | null
                    {}                                    | {"a": [1]}
                    {"enum": ["a", "b"]}                  | "b"
                    {"enum": [1, null]}                   | null
                    {"format": "uuid"}                    | "018f4c3a-9d2e-7b1a-8c4d-5e6f7a8b9c0d"
                    {"format": "uuid"}                    | "018F4C3A-9D2E-7B1A-8C4D-5E6F7A8B9C0D"
                    {"format": "uuid"}                    | null
                    {"format": "date-time"}               | "2026-03-01T12:00:00Z"
                    {"format": "date-time"}               | "2026-03-01T12:00:00.123456Z"
                    {"format": "date-time"}               | "2026-03-01T13:00:00+01:00"
                    {"format": "int32"}                   | 2147483647
                    {"format": "int32"}                   | -2147483648
                    {"format": "int64"}                   | 9223372036854775807
                    {"format": "binary"}                  | "anything"
                    {"minimum": 1, "maximum": 3}          | 1
                    {"minimum": 1, "maximum": 3}          | 3
                    {"minimum": 0, "maximum": 1}          | 0.2
                    {"minimum": 1}                        | "text is not held against it"
                    {"items": {"type": "string"}}         | []
                    {"items": {"type": "string"}}         | ["a", "b"]
                    {"items": {"type": "string"}}         | "no list is not held against it"
                    {"required": ["a"]}                   | {"a": null}
                    {"required": ["a"]}                   | "no object"
                    {"properties": {"a": {"type": "string"}}} | {"a": "x", "b": 1}
                    {"properties": {"a": {"type": "string"}}} | {}
                    {"additionalProperties": false}       | {}
                    {"additionalProperties": true}        | {"a": 1}
                    {"additionalProperties": {"type": "string"}} | {"a": "x", "b": "y"}
                    {"properties": {"a": {}}, "additionalProperties": false} | {"a": 1}
                    {"properties": {"a": {}}, "additionalProperties": {"type": "string"}} | {"a": 1}
                    {"oneOf": [{"type": "string"}, {"type": "null"}]} | null
                    {"oneOf": [{"type": "string"}, {"type": "null"}]} | "a"
                    {"$ref": "#/components/schemas/Word"} | "a"
                    {"$ref": "#/components/schemas/Pair"} | {"left": "b"}
                    {"$ref": "#/components/schemas/Pair"} | {"left": "a", "right": null}
                    {"$ref": "#/components/schemas/Pair"} | {"left": "a", "right": 7}
                    {"type": "string", "description": "Said to a reader."} | "a"
                    {"type": "integer", "default": 50}    | 7
                    """)
    void valueThatFitsHasNoProblems(String schema, String value) {
        assertThat(problems(schema, value)).isEmpty();
    }

    /**
     * One case to a row: the schema, the value and what is wrong with it. A row that begins with a
     * space goes on with the row before it.
     */
    private static final String DOES_NOT_FIT =
            """
            {"type": "string"} | 5 | $: is a number and not string
            {"type": "string"} | null | $: is null and not string
            {"type": "boolean"} | "true" | $: is a string and not boolean
            {"type": "null"} | "null" | $: is a string and not null
            {"type": "null"} | false | $: is a boolean and not null
            {"type": "number"} | "5" | $: is a string and not number
            {"type": "integer"} | 5.5 | $: is a number and not integer
            {"type": "integer"} | "5" | $: is a string and not integer
            {"type": "array"} | {} | $: is an object and not array
            {"type": "object"} | [] | $: is an array and not object
            {"type": ["string", "null"]} | 5 | $: is a number and not string or null
            {"enum": ["a", "b"]} | "c" | $: is "c" and not one of ["a","b"]
            {"enum": ["a", "b"]} | "A" | $: is "A" and not one of ["a","b"]
            {"enum": ["a"]} | null | $: is null and not one of ["a"]
            {"format": "uuid"} | "x" | $: is not a UUID
            {"format": "uuid"} | "1-1-1-1-1" | $: is not a UUID
            {"format": "uuid"} | "018f4c3a9d2e7b1a8c4d5e6f7a8b9c0d" | $: is not a UUID
            {"format": "date-time"} | "2026-03-01" | $: is not a time with its time zone
            {"format": "date-time"} | "2026-03-01T12:00:00"
                | $: is not a time with its time zone
            {"format": "date-time"} | "noon" | $: is not a time with its time zone
            {"format": "int32"} | 2147483648 | $: is too large or too small for its format
            {"format": "int32"} | -2147483649 | $: is too large or too small for its format
            {"format": "int64"} | 9223372036854775808
                | $: is too large or too small for its format
            {"minimum": 1} | 0 | $: is less than 1
            {"minimum": 0} | -0.1 | $: is less than 0
            {"maximum": 3} | 4 | $: is more than 3
            {"maximum": 1} | 1.01 | $: is more than 1
            {"items": {"type": "string"}} | ["a", 1] | $[1]: is a number and not string
            {"required": ["a", "b"]} | {"a": 1} | $: has no b
            {"properties": {"a": {"type": "string"}}} | {"a": 1}
                | $.a: is a number and not string
            {"additionalProperties": false} | {"a": 1} | $: has the field a, which is not one
            {"properties": {"a": {}}, "additionalProperties": false} | {"a": 1, "b": 2}
                | $: has the field b, which is not one
            {"additionalProperties": {"type": "string"}} | {"a": 1}
                | $.a: is a number and not string
            {"oneOf": [{"type": "string"}, {"type": "null"}]} | 5
                | $: fits 0 of the 2 alternatives and not exactly one
            {"oneOf": [{"type": "string"}, {"enum": ["a"]}]} | "a"
                | $: fits 2 of the 2 alternatives and not exactly one
            {"$ref": "#/components/schemas/Word"} | "c" | $: is "c" and not one of ["a","b"]
            {"$ref": "#/components/schemas/Pair"} | {} | $: has no left
            {"$ref": "#/components/schemas/Pair"} | {"left": "c"}
                | $.left: is "c" and not one of ["a","b"]
            {"$ref": "#/components/schemas/Pair"} | {"left": "a", "right": "7"}
                | $.right: is a string and not integer or null
            {"$ref": "#/components/schemas/Pair"} | {"left": "a", "more": 1}
                | $: has the field more, which is not one
            {"type": "array", "items": {"$ref": "#/components/schemas/Pair"}}
                | [{"left": "a"}, {"left": 1}] | $[1].left: is a number and not string
            """;

    static Stream<Arguments> valuesThatDoNotFit() {
        return DOES_NOT_FIT
                .replaceAll("\\n +", " ")
                .lines()
                .map(row -> arguments((Object[]) row.split("\\s*\\|\\s*")));
    }

    @ParameterizedTest
    @MethodSource("valuesThatDoNotFit")
    void valueThatDoesNotFitIsNamedWithItsPlace(String schema, String value, String problem) {
        assertThat(problems(schema, value)).contains(problem);
    }

    @Test
    void everyProblemOfAValueIsNamedAndNotOnlyTheFirst() {
        assertThat(
                        problems(
                                """
                                {"type": "object", "required": ["a", "b"],
                                 "additionalProperties": false,
                                 "properties": {"c": {"type": "string"}, "d": {"type": "array",
                                     "items": {"type": "integer", "minimum": 1}}}}
                                """,
                                "{\"c\": 1, \"d\": [0, \"x\"], \"e\": true}"))
                .containsExactlyInAnyOrder(
                        "$: has no a",
                        "$: has no b",
                        "$.c: is a number and not string",
                        "$.d[0]: is less than 1",
                        "$.d[1]: is a string and not integer",
                        "$: has the field e, which is not one");
    }

    @Test
    void valueThatFitsOnlyPartOfASchemaDoesNotFit() {
        // Every keyword of a schema is held against the value, not only the first that is there.
        assertThat(problems("{\"type\": \"string\", \"enum\": [\"a\"]}", "\"b\"")).hasSize(1);
        assertThat(problems("{\"enum\": [\"a\"], \"type\": \"string\"}", "\"b\"")).hasSize(1);
        assertThat(problems("{\"type\": \"string\", \"format\": \"uuid\"}", "\"b\"")).hasSize(1);
        assertThat(problems("{\"type\": \"integer\", \"maximum\": 3}", "4")).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    {"pattern": "a+"}                 | does not know the keyword pattern
                    {"minItems": 1}                   | does not know the keyword minItems
                    {"maxLength": 3}                  | does not know the keyword maxLength
                    {"anyOf": [{}]}                   | does not know the keyword anyOf
                    {"allOf": [{}]}                   | does not know the keyword allOf
                    {"nullable": true}                | does not know the keyword nullable
                    {"properties": {"a": {"const": 1}}} | does not know the keyword const, at $.a
                    {"format": "email"}               | does not know the format email
                    {"type": "text"}                  | does not know the type text
                    {"$ref": "#/components/schemas/Nothing"} | no schema with the name Nothing
                    {"$ref": "Word"}                  | A schema is named by #/components/schemas/
                    """)
    void schemaThatSaysWhatIsNotCheckedIsRefused(String schema, String message) {
        // Otherwise the document could say something that no test holds it to.
        assertThatThrownBy(() -> problems(schema, "{\"a\": \"x\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    @Test
    void schemaThatIsNoObjectIsRefused() {
        assertThatThrownBy(() -> problems("true", "1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be a JSON object");
    }

    private List<String> problems(String schema, String value) {
        JsonNode schemaNode = json.readTree(schema);
        return check.problems(schemaNode, json.readTree(value));
    }
}
