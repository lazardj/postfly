package org.postfly.connections.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** Which rules are accepted when they are saved, and what the refusal says. */
class FilterRulesTests {

    @Test
    void readsTheExampleFromTheDocumentation() {
        FilterRules rules =
                parse(
                        """
                        [
                          {"path": "$.type", "op": "eq", "value": "invoice.paid"},
                          {"path": "$.data.object.amount", "op": "gte", "value": 1000},
                          {"header": "X-GitHub-Event", "op": "in", "value": ["push", "release"]}
                        ]
                        """);

        assertThat(rules.size()).isEqualTo(3);
        assertThat(rules.isEmpty()).isFalse();
    }

    @Test
    void nothingAndAnEmptyListAreNoRules() {
        assertThat(FilterRules.parse(null).isEmpty()).isTrue();
        assertThat(parse("null").isEmpty()).isTrue();
        assertThat(parse("[]").isEmpty()).isTrue();
        assertThat(FilterRules.matchAll().isEmpty()).isTrue();
        assertThat(FilterRules.matchAll().size()).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"path\": \"$.a\", \"op\": \"eq\", \"value\": \"x\"}",
                "{\"path\": \"$.a\", \"op\": \"eq\", \"value\": 1.5}",
                "{\"path\": \"$.a\", \"op\": \"eq\", \"value\": true}",
                "{\"path\": \"$.a\", \"op\": \"eq\", \"value\": null}",
                "{\"path\": \"$.a\", \"op\": \"neq\", \"value\": \"x\"}",
                "{\"path\": \"$.a\", \"op\": \"in\", \"value\": [\"x\", 1, true, null]}",
                "{\"path\": \"$.a\", \"op\": \"contains\", \"value\": \"x\"}",
                "{\"path\": \"$.a\", \"op\": \"contains\", \"value\": 1}",
                "{\"path\": \"$.a\", \"op\": \"exists\"}",
                "{\"path\": \"$.a\", \"op\": \"exists\", \"value\": true}",
                "{\"path\": \"$.a\", \"op\": \"exists\", \"value\": false}",
                "{\"path\": \"$.a\", \"op\": \"gt\", \"value\": 1}",
                "{\"path\": \"$.a\", \"op\": \"gte\", \"value\": -1.5}",
                "{\"path\": \"$.a\", \"op\": \"lt\", \"value\": 1e9}",
                "{\"path\": \"$.a\", \"op\": \"lte\", \"value\": 0}",
                "{\"header\": \"X-A\", \"op\": \"eq\", \"value\": \"x\"}",
                "{\"header\": \"X-A\", \"op\": \"neq\", \"value\": \"\"}",
                "{\"header\": \"X-A\", \"op\": \"in\", \"value\": [\"x\", \"y\"]}",
                "{\"header\": \"X-A\", \"op\": \"contains\", \"value\": \"x\"}",
                "{\"header\": \"X-A\", \"op\": \"exists\"}",
                "{\"header\": \"X-A\", \"op\": \"exists\", \"value\": false}",
                "{\"header\": \"X-A\", \"op\": \"gt\", \"value\": 1}",
                "{\"header\": \"x_a.b~1\", \"op\": \"exists\"}",
                // The order of the fields does not matter.
                "{\"value\": 1, \"op\": \"eq\", \"path\": \"$.a\"}",
            })
    void acceptsEveryOperatorWithAValueItCanUse(String rule) {
        assertThat(parse("[" + rule + "]").size()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "$",
                "$.a",
                "$.a.b.c",
                "$.a_b-c",
                "$.a1",
                "$._a",
                "$.k\u00e4se",
                "$['a']",
                "$[\\\"a\\\"]",
                "$['a.b']",
                "$['a b']",
                "$['a(b)']",
                "$['a']['b']",
                "$.a['b'].c",
                "$[0]",
                "$.a[0]",
                "$.a[-1]",
                "$.a[0].b[12].c",
                "$.a[0][1]",
            })
    void acceptsAPathOfNamesAndPositions(String path) {
        String rules = "[{\"path\": \"%s\", \"op\": \"exists\"}]".formatted(path);

        assertThatCode(() -> parse(rules)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"type", "data.object", "@.type", "", " ", " $.type", ".type", "/type"})
    void refusesAPathThatDoesNotStartAtTheRoot(String path) {
        assertRefused(pathRule(path), "Rule 1: \"path\" must start with $");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "$.", "$..", "$[", "$[]", "$.a b", "$.a[x]", "$$", "$.a..", "$['a", "$.a[0",
            })
    void refusesAPathThatIsNotJsonPath(String path) {
        assertRefused(pathRule(path), "Rule 1: \"path\" is not a valid JSONPath");
    }

    /** A rule compares one value, so its path must lead to exactly one place. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "$.*",
                "$.items[*]",
                "$.items[*].sku",
                "$..sku",
                "$..*",
                "$.items[?(@.sku=='a')]",
                "$.items[?(@.price > 10)].sku",
                "$.items[?(@.sku =~ /a.*/)]",
                "$.tags[0:1]",
                "$.tags[:2]",
                "$.tags[1:]",
                "$.tags[0,1]",
                "$['a','b']",
                "$.tags.length()",
                "$.prices.sum()",
                "$.tags.first()",
                "$.keys()",
            })
    void refusesAPathThatCanSelectSeveralValuesOrCallsAFunction(String path) {
        assertRefused(pathRule(path), "Rule 1: \"path\" must select a single value");
    }

    /**
     * The library would read most of these as a property with an unusual name. They are far more
     * likely to be typing mistakes, and such a rule would silently match nothing.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "$.a[",
                "$.a]",
                "$.a[0]]",
                "$.a{b}",
                "$.a,b",
                "$.a:b",
                "$.a/b",
                "$.a=1",
                "$.a$b",
                "$.1a",
                "$.a.[0]",
                "$[ 0 ]",
                "$[ 'a' ]",
                "$.a[1.5]",
                "$.a[+1]",
                "$.type ",
                "$ .type",
            })
    void refusesAPathThatIsNotWrittenAsNamesAndPositions(String path) {
        assertRefused(pathRule(path), "Rule 1: \"path\" ");
    }

    @Test
    void refusesAPathThatIsTooLong() {
        String longest = "$." + "a".repeat(498);
        String tooLong = "$." + "a".repeat(499);

        assertThatCode(() -> parse(pathRule(longest))).doesNotThrowAnyException();
        assertRefused(pathRule(tooLong), "Rule 1: \"path\" is longer than 500 characters");
    }

    @ParameterizedTest
    @MethodSource("rulesThatAreRefused")
    void refusesARuleAndSaysWhy(String rules, String message) {
        assertRefused(rules, message);
    }

    @Test
    void messagesAreWholeSentences() {
        assertThatThrownBy(() -> parse("{}"))
                .hasMessage("Filter rules must be a JSON list of rules.");
        assertThatThrownBy(() -> parse("[5]")).hasMessage("Rule 1: must be a JSON object.");
        assertThatThrownBy(() -> parse("[{\"path\": \"$.a\", \"op\": \"like\"}]"))
                .hasMessage(
                        "Rule 1: \"op\" must be one of eq, neq, in, contains, exists, gt, gte, lt,"
                                + " lte.");
        assertThatThrownBy(() ->
                        parse(
                                "[{\"path\": \"$.a\", \"op\": \"exists\"},"
                                        + " {\"path\": \"b\", \"op\": \"exists\"}]"))
                .hasMessage("Rule 2: \"path\" must start with $.");
    }

    /** A request can call a field anything, and as long as it likes. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "[{\"path\": \"$.a\", \"op\": \"exists\", \"my note\": 1}]",
                "[{\"path\": \"$.a\", \"op\": \"exists\", \"<b>\": 1}]",
                "[{\"path\": \"$.a\", \"op\": \"exists\", \"a\\nb\": 1}]",
                "[{\"path\": \"$.a\", \"op\": \"exists\", \"\": 1}]",
            })
    void nameOfAnUnknownFieldIsRepeatedOnlyIfItIsPlain(String rules) {
        assertThatThrownBy(() -> parse(rules))
                .hasMessage(
                        "Rule 1: unknown field. A rule has \"path\" or \"header\", \"op\" and"
                                + " \"value\".");
        assertThatThrownBy(() -> parse("[{\"path\": \"$.a\", \"op\": \"exists\", \"my_note\": 1}]"))
                .hasMessage(
                        "Rule 1: unknown field \"my_note\". A rule has \"path\" or \"header\","
                                + " \"op\" and \"value\".");
    }

    static Stream<Arguments> rulesThatAreRefused() {
        String oneOf = "\"op\" must be one of eq, neq, in, contains, exists, gt, gte, lt, lte";
        String simple = "must be a string, a number, true, false or null";
        String headerText = "must be a string when the rule is about a header";
        return Stream.of(
                // Not a list of rules.
                Arguments.of("{}", "Filter rules must be a JSON list of rules"),
                Arguments.of("\"$.type\"", "Filter rules must be a JSON list of rules"),
                Arguments.of("1", "Filter rules must be a JSON list of rules"),
                Arguments.of(
                        "{\"path\": \"$.a\", \"op\": \"exists\"}",
                        "Filter rules must be a JSON list of rules"),
                // Not a rule.
                Arguments.of("[1]", "Rule 1: must be a JSON object"),
                Arguments.of("[\"$.a\"]", "Rule 1: must be a JSON object"),
                Arguments.of("[null]", "Rule 1: must be a JSON object"),
                Arguments.of("[[]]", "Rule 1: must be a JSON object"),
                // What the rule looks at.
                Arguments.of("[{}]", "Rule 1: needs either \"path\" or \"header\""),
                Arguments.of(
                        "[{\"op\": \"eq\", \"value\": 1}]",
                        "Rule 1: needs either \"path\" or \"header\""),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"header\": \"X-A\", \"op\": \"exists\"}]",
                        "Rule 1: cannot have both \"path\" and \"header\""),
                Arguments.of(
                        "[{\"path\": 1, \"op\": \"exists\"}]", "Rule 1: \"path\" must be a string"),
                Arguments.of(
                        "[{\"path\": null, \"op\": \"exists\"}]",
                        "Rule 1: \"path\" must be a string"),
                Arguments.of(
                        "[{\"path\": [\"$.a\"], \"op\": \"exists\"}]",
                        "Rule 1: \"path\" must be a string"),
                Arguments.of(
                        "[{\"header\": 1, \"op\": \"exists\"}]",
                        "Rule 1: \"header\" must be a string"),
                Arguments.of(
                        "[{\"header\": \"\", \"op\": \"exists\"}]",
                        "Rule 1: \"header\" is not a valid header name"),
                Arguments.of(
                        "[{\"header\": \"X A\", \"op\": \"exists\"}]",
                        "Rule 1: \"header\" is not a valid header name"),
                Arguments.of(
                        "[{\"header\": \"X-A:\", \"op\": \"exists\"}]",
                        "Rule 1: \"header\" is not a valid header name"),
                Arguments.of(
                        "[{\"header\": \"X-\u00c4\", \"op\": \"exists\"}]",
                        "Rule 1: \"header\" is not a valid header name"),
                // Fields that a rule does not have.
                Arguments.of(
                        "[{\"path\": \"$.a\", \"operator\": \"eq\", \"value\": 1}]",
                        "Rule 1: unknown field \"operator\""),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"eq\", \"value\": 1, \"note\": \"x\"}]",
                        "Rule 1: unknown field \"note\""),
                Arguments.of(
                        "[{\"Path\": \"$.a\", \"op\": \"exists\"}]",
                        "Rule 1: unknown field \"Path\""),
                // The operator.
                Arguments.of("[{\"path\": \"$.a\", \"value\": 1}]", "Rule 1: " + oneOf),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"equals\", \"value\": 1}]",
                        "Rule 1: " + oneOf),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"EQ\", \"value\": 1}]", "Rule 1: " + oneOf),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"==\", \"value\": 1}]", "Rule 1: " + oneOf),
                Arguments.of("[{\"path\": \"$.a\", \"op\": 1, \"value\": 1}]", "Rule 1: " + oneOf),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": null, \"value\": 1}]", "Rule 1: " + oneOf),
                // The value.
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"eq\"}]", "Rule 1: \"value\" is missing"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"gt\"}]", "Rule 1: \"value\" is missing"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"in\"}]", "Rule 1: \"value\" is missing"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"eq\", \"value\": {\"a\": 1}}]",
                        "Rule 1: \"value\" " + simple),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"neq\", \"value\": [1]}]",
                        "Rule 1: \"value\" " + simple),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"contains\", \"value\": [\"a\"]}]",
                        "Rule 1: \"value\" " + simple),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"in\", \"value\": \"x\"}]",
                        "Rule 1: \"value\" must be a list with at least one entry for in"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"in\", \"value\": []}]",
                        "Rule 1: \"value\" must be a list with at least one entry for in"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"in\", \"value\": [1, [2]]}]",
                        "Rule 1: every entry of \"value\" " + simple),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"in\", \"value\": [{\"a\": 1}]}]",
                        "Rule 1: every entry of \"value\" " + simple),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"gt\", \"value\": \"10\"}]",
                        "Rule 1: \"value\" must be a number for gt"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"gte\", \"value\": true}]",
                        "Rule 1: \"value\" must be a number for gte"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"lt\", \"value\": [1]}]",
                        "Rule 1: \"value\" must be a number for lt"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"lte\", \"value\": null}]",
                        "Rule 1: \"value\" must be a number for lte"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"exists\", \"value\": \"yes\"}]",
                        "Rule 1: \"value\" must be true or false for exists"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"exists\", \"value\": 1}]",
                        "Rule 1: \"value\" must be true or false for exists"),
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"exists\", \"value\": null}]",
                        "Rule 1: \"value\" must be true or false for exists"),
                // A header is text, so only text can be equal to it or be a part of it.
                Arguments.of(
                        "[{\"header\": \"X-A\", \"op\": \"eq\", \"value\": 1}]",
                        "Rule 1: \"value\" " + headerText),
                Arguments.of(
                        "[{\"header\": \"X-A\", \"op\": \"neq\", \"value\": null}]",
                        "Rule 1: \"value\" " + headerText),
                Arguments.of(
                        "[{\"header\": \"X-A\", \"op\": \"contains\", \"value\": true}]",
                        "Rule 1: \"value\" " + headerText),
                Arguments.of(
                        "[{\"header\": \"X-A\", \"op\": \"in\", \"value\": [\"a\", 1]}]",
                        "Rule 1: every entry of \"value\" " + headerText),
                Arguments.of(
                        "[{\"header\": \"X-A\", \"op\": \"gt\", \"value\": \"1\"}]",
                        "Rule 1: \"value\" must be a number for gt"),
                // The message names the rule that is wrong.
                Arguments.of(
                        "[{\"path\": \"$.a\", \"op\": \"exists\"}, {\"path\": \"$.b\"}]",
                        "Rule 2: " + oneOf),
                Arguments.of(
                        "[{\"header\": \"X-A\", \"op\": \"exists\"},"
                                + " {\"path\": \"$.b\", \"op\": \"exists\"},"
                                + " {\"path\": \"b\", \"op\": \"exists\"}]",
                        "Rule 3: \"path\" must start with $"));
    }

    private static String pathRule(String path) {
        return "[{\"path\": \"%s\", \"op\": \"exists\"}]".formatted(path);
    }

    private static void assertRefused(String rules, String message) {
        assertThatThrownBy(() -> parse(rules))
                .isInstanceOfSatisfying(
                        InvalidFilterRulesException.class,
                        e -> assertThat(e.field()).isEqualTo("filterRules"))
                .hasMessageStartingWith(message)
                .satisfies(e -> assertThat(e.getMessage()).endsWith(".").doesNotEndWith(".."));
    }

    private static FilterRules parse(String rules) {
        return FilterRules.parse(JsonMapper.shared().readTree(rules));
    }
}
