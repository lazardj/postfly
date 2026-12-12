package org.postfly.connections.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import tools.jackson.databind.json.JsonMapper;

/** What each operator matches, for values in the body and for headers. */
class FilterMatchingTests {

    private static final List<Header> HEADERS =
            List.of(
                    new Header("X-GitHub-Event", "push"),
                    new Header("X-Attempt", "3"),
                    new Header("X-Empty", ""),
                    new Header("X-Tag", "a"),
                    new Header("X-Tag", "b"));

    @ParameterizedTest(name = "{0} | {1} eq {2} -> {3}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    {"type":"invoice.paid"} | $.type | "invoice.paid" | true
                    {"type":"invoice.paid"} | $.type | "invoice.created" | false
                    {"type":"invoice.paid"} | $.type | "Invoice.Paid" | false
                    {"type":"invoice.paid"} | $.type | "invoice" | false
                    {"s":""} | $.s | "" | true
                    # Numbers are compared by their value.
                    {"n":1000} | $.n | 1000 | true
                    {"n":1000} | $.n | 1000.0 | true
                    {"n":1000} | $.n | 1e3 | true
                    {"n":1000.00} | $.n | 1000 | true
                    {"n":1000} | $.n | 1001 | false
                    {"n":0.1} | $.n | 0.1 | true
                    {"n":-5} | $.n | -5 | true
                    {"n":12345678901234567890123} | $.n | 12345678901234567890123 | true
                    {"n":12345678901234567890123} | $.n | 12345678901234567890124 | false
                    # Values of different types are never equal.
                    {"n":1000} | $.n | "1000" | false
                    {"n":"1000"} | $.n | 1000 | false
                    {"ok":true} | $.ok | true | true
                    {"ok":true} | $.ok | false | false
                    {"ok":true} | $.ok | "true" | false
                    {"ok":true} | $.ok | 1 | false
                    # null is a value. A missing value is not null.
                    {"n":null} | $.n | null | true
                    {"n":0} | $.n | null | false
                    {"n":""} | $.n | null | false
                    {} | $.n | null | false
                    # Objects and lists are equal to nothing.
                    {"o":{"a":1}} | $.o | "a" | false
                    {"l":["a"]} | $.l | "a" | false
                    # Nested values.
                    {"data":{"object":{"amount":2500}}} | $.data.object.amount | 2500 | true
                    {"data":{"object":{"amount":2500}}} | $.data.object.missing | 2500 | false
                    {"data":{"object":{"amount":2500}}} | $.data.missing.amount | 2500 | false
                    {"data":"text"} | $.data.object | "text" | false
                    # Positions in a list, also counted from the end.
                    {"tags":["a","b"]} | $.tags[0] | "a" | true
                    {"tags":["a","b"]} | $.tags[1] | "b" | true
                    {"tags":["a","b"]} | $.tags[-1] | "b" | true
                    {"tags":["a","b"]} | $.tags[-2] | "a" | true
                    {"tags":["a",null]} | $.tags[1] | null | true
                    {"tags":["a","b"]} | $.tags[2] | null | false
                    {"tags":["a","b"]} | $.tags[-3] | null | false
                    {"items":[{"sku":"x"},{"sku":"y"}]} | $.items[1].sku | "y" | true
                    # A body that is not an object.
                    "hello" | $ | "hello" | true
                    42 | $ | 42 | true
                    [1,2] | $[1] | 2 | true
                    """)
    void eq(String body, String path, String value, boolean expected) {
        assertThat(matchesPath(body, path, "eq", value)).isEqualTo(expected);
    }

    /** neq is the opposite of eq in every case, so it also matches a value that is missing. */
    @ParameterizedTest(name = "{0} | {1} neq {2} -> {3}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    {"type":"a"} | $.type | "a" | false
                    {"type":"a"} | $.type | "b" | true
                    {} | $.type | "a" | true
                    {"type":null} | $.type | "a" | true
                    {"type":null} | $.type | null | false
                    {} | $.type | null | true
                    {"n":1000} | $.n | 1000.0 | false
                    {"n":1000} | $.n | "1000" | true
                    {"tags":["a"]} | $.tags[3] | "a" | true
                    """)
    void neq(String body, String path, String value, boolean expected) {
        assertThat(matchesPath(body, path, "neq", value)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} | {1} in {2} -> {3}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    {"type":"push"} | $.type | ["push","release"] | true
                    {"type":"release"} | $.type | ["push","release"] | true
                    {"type":"issues"} | $.type | ["push","release"] | false
                    {"type":"Push"} | $.type | ["push"] | false
                    {} | $.type | ["push"] | false
                    {"n":2} | $.n | [1,2.0,3] | true
                    {"n":"2"} | $.n | [1,2,3] | false
                    {"n":null} | $.n | [null,1] | true
                    {} | $.n | [null] | false
                    {"l":["push"]} | $.l | ["push"] | false
                    """)
    void in(String body, String path, String value, boolean expected) {
        assertThat(matchesPath(body, path, "in", value)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} | {1} contains {2} -> {3}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    # Text contains text as a part of it.
                    {"type":"invoice.paid"} | $.type | "paid" | true
                    {"type":"invoice.paid"} | $.type | "invoice." | true
                    {"type":"invoice.paid"} | $.type | "invoice.paid" | true
                    {"type":"invoice.paid"} | $.type | "Paid" | false
                    {"type":"invoice.paid"} | $.type | "refund" | false
                    {"type":"invoice.paid"} | $.type | "" | true
                    {"s":"abc1"} | $.s | 1 | false
                    # A list contains a value as one of its entries.
                    {"tags":["a","b"]} | $.tags | "a" | true
                    {"tags":["a","b"]} | $.tags | "c" | false
                    {"tags":["ab"]} | $.tags | "a" | false
                    {"tags":[]} | $.tags | "a" | false
                    {"nums":[1,2]} | $.nums | 2.0 | true
                    {"nums":[1,2]} | $.nums | "2" | false
                    {"nums":[1,null]} | $.nums | null | true
                    {"items":[{"sku":"a"}]} | $.items | "a" | false
                    # Nothing else contains anything.
                    {"n":123} | $.n | "2" | false
                    {"n":123} | $.n | 2 | false
                    {"o":{"a":1}} | $.o | "a" | false
                    {"n":null} | $.n | null | false
                    {} | $.tags | "a" | false
                    """)
    void contains(String body, String path, String value, boolean expected) {
        assertThat(matchesPath(body, path, "contains", value)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} | {1} {2} {3} -> {4}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    {"n":1000} | $.n | gt | 999 | true
                    {"n":1000} | $.n | gt | 999.99 | true
                    {"n":1000} | $.n | gt | 1000 | false
                    {"n":1000} | $.n | gt | 1000.0 | false
                    {"n":1000} | $.n | gte | 1000 | true
                    {"n":1000} | $.n | gte | 1000.01 | false
                    {"n":1000} | $.n | lt | 1001 | true
                    {"n":1000} | $.n | lt | 1000 | false
                    {"n":1000} | $.n | lte | 1000 | true
                    {"n":1000} | $.n | lte | 999 | false
                    {"n":-1.5} | $.n | lt | 0 | true
                    {"n":-1.5} | $.n | gt | -2 | true
                    {"n":1e3} | $.n | gte | 1000 | true
                    {"n":0.30000000000000004} | $.n | gt | 0.3 | true
                    {"n":12345678901234567890123} | $.n | gt | 12345678901234567890122 | true
                    {"data":{"object":{"amount":2500}}} | $.data.object.amount | gte | 1000 | true
                    {"data":{"object":{"amount":999}}} | $.data.object.amount | gte | 1000 | false
                    # Only a number can be compared. In a body, "1000" in quotes is text.
                    {"n":"1000"} | $.n | gt | 1 | false
                    {"n":"1000"} | $.n | lt | 5000 | false
                    {"n":null} | $.n | gt | -1 | false
                    {"n":null} | $.n | lte | 1 | false
                    {"n":true} | $.n | gt | 0 | false
                    {"n":[5]} | $.n | gt | 0 | false
                    {"n":{"v":5}} | $.n | gt | 0 | false
                    {} | $.n | gt | 0 | false
                    {} | $.n | gte | 0 | false
                    {} | $.n | lt | 0 | false
                    {} | $.n | lte | 0 | false
                    """)
    void comparisons(String body, String path, String op, String value, boolean expected) {
        assertThat(matchesPath(body, path, op, value)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} | {1} exists -> {2}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    {"a":1} | $.a | true
                    {"a":""} | $.a | true
                    {"a":false} | $.a | true
                    {"a":[]} | $.a | true
                    # A value that is null is there.
                    {"a":null} | $.a | true
                    {} | $.a | false
                    {"A":1} | $.a | false
                    {"a":{"b":1}} | $.a.b | true
                    {"a":{}} | $.a.b | false
                    {"a":1} | $.a.b | false
                    {"a":null} | $.a.b | false
                    {} | $.a.b | false
                    {"l":[1]} | $.l[0] | true
                    {"l":[1]} | $.l[1] | false
                    {"l":[1]} | $.l[-1] | true
                    {"l":[1]} | $.l[-2] | false
                    {"l":[]} | $.l[0] | false
                    {"l":{"0":1}} | $.l[0] | false
                    {} | $ | true
                    """)
    void exists(String body, String path, boolean present) {
        String withoutValue = "[{\"path\": \"%s\", \"op\": \"exists\"}]".formatted(path);

        assertThat(matches(withoutValue, body)).isEqualTo(present);
        assertThat(matchesPath(body, path, "exists", "true")).isEqualTo(present);
        assertThat(matchesPath(body, path, "exists", "false")).isEqualTo(!present);
    }

    /** These paths have quotes in them, which the tables above cannot hold. */
    @Test
    void pathsInBrackets() {
        String body = "{\"a.b\": 1, \"a b\": 2, \"a(b)\": 3, \"it's\": 4, \"k\u00e4se\": 5}";

        assertThat(matchesPath(body, "$['a.b']", "eq", "1")).isTrue();
        assertThat(matchesPath(body, "$['a b']", "eq", "2")).isTrue();
        assertThat(matchesPath(body, "$['a(b)']", "eq", "3")).isTrue();
        assertThat(matchesPath(body, "$[\\\"it's\\\"]", "eq", "4")).isTrue();
        assertThat(matchesPath(body, "$['k\u00e4se']", "eq", "5")).isTrue();
        assertThat(matchesPath(body, "$[\\\"a.b\\\"]", "eq", "1")).isTrue();
        assertThat(matchesPath(body, "$['a']['b']", "exists", "true")).isFalse();
    }

    @ParameterizedTest(name = "{0} {1} {2} -> {3}")
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '`',
            textBlock =
                    """
                    X-GitHub-Event | eq | "push" | true
                    X-GitHub-Event | eq | "Push" | false
                    X-GitHub-Event | eq | "pus" | false
                    # The case of a header's name does not matter.
                    x-github-event | eq | "push" | true
                    X-GITHUB-EVENT | eq | "push" | true
                    X-Empty | eq | "" | true
                    X-Missing | eq | "push" | false
                    X-Missing | eq | "" | false
                    X-GitHub-Event | neq | "push" | false
                    X-GitHub-Event | neq | "release" | true
                    X-Missing | neq | "push" | true
                    X-GitHub-Event | in | ["push","release"] | true
                    X-GitHub-Event | in | ["release","issues"] | false
                    X-Missing | in | ["push"] | false
                    X-GitHub-Event | contains | "us" | true
                    X-GitHub-Event | contains | "US" | false
                    X-GitHub-Event | contains | "" | true
                    X-Missing | contains | "" | false
                    # A header is text. For a comparison it is read as a number.
                    X-Attempt | gt | 2 | true
                    X-Attempt | gt | 3 | false
                    X-Attempt | gte | 3 | true
                    X-Attempt | gte | 3.0 | true
                    X-Attempt | lt | 3.5 | true
                    X-Attempt | lte | 2 | false
                    X-GitHub-Event | gt | 0 | false
                    X-GitHub-Event | lt | 0 | false
                    X-Empty | gt | -1 | false
                    X-Missing | lt | 100 | false
                    # Of a header that is sent several times, the first value counts.
                    X-Tag | eq | "a" | true
                    X-Tag | eq | "b" | false
                    X-Tag | in | ["b"] | false
                    """)
    void headerRules(String header, String op, String value, boolean expected) {
        String rules =
                "[{\"header\": \"%s\", \"op\": \"%s\", \"value\": %s}]"
                        .formatted(header, op, value);

        assertThat(matches(rules, "{}")).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "X-GitHub-Event, true",
        "x-github-event, true",
        "X-Empty, true",
        "X-Missing, false"
    })
    void headerExists(String header, boolean present) {
        String exists = "[{\"header\": \"%s\", \"op\": \"exists\"}]".formatted(header);
        String absent =
                "[{\"header\": \"%s\", \"op\": \"exists\", \"value\": false}]".formatted(header);

        assertThat(matches(exists, "{}")).isEqualTo(present);
        assertThat(matches(absent, "{}")).isEqualTo(!present);
    }

    @ParameterizedTest
    @ValueSource(strings = {" 3", "3 ", "3.0", "+3", "3e0", "0.3e1"})
    void headerWrittenAsANumberIsComparedAsOne(String sent) {
        List<Header> headers = List.of(new Header("X-Attempt", sent));
        String rules = "[{\"header\": \"X-Attempt\", \"op\": \"gte\", \"value\": 3}]";

        assertThat(parse(rules).matches(new FilterSubject(headers, new byte[0]))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"three", "3 times", "0x3", "3,0", "NaN", "Infinity", "--3"})
    void headerThatIsNotANumberIsNeverGreaterOrLess(String sent) {
        List<Header> headers = List.of(new Header("X-Attempt", sent));

        for (String op : List.of("gt", "gte", "lt", "lte")) {
            String rules =
                    "[{\"header\": \"X-Attempt\", \"op\": \"%s\", \"value\": 0}]".formatted(op);
            assertThat(parse(rules).matches(new FilterSubject(headers, new byte[0]))).isFalse();
        }
    }

    /** No rule about a path matches such a body: not even neq, or exists with false. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "   ",
                "not json",
                "{",
                "{\"a\": 1",
                "{\"a\": 1} trailing",
                "{\"a\": 1}{\"a\": 1}",
                "{'a': 1}",
                "{a: 1}",
                "a=1&b=2",
                "<a>1</a>",
            })
    void bodyThatIsNotJsonMatchesNoPathRule(String body) {
        assertThat(matchesPath(body, "$.a", "eq", "1")).isFalse();
        assertThat(matchesPath(body, "$.a", "neq", "1")).isFalse();
        assertThat(matchesPath(body, "$.a", "in", "[1]")).isFalse();
        assertThat(matchesPath(body, "$.a", "contains", "1")).isFalse();
        assertThat(matchesPath(body, "$.a", "exists", "true")).isFalse();
        assertThat(matchesPath(body, "$.a", "exists", "false")).isFalse();
        assertThat(matchesPath(body, "$.a", "gt", "0")).isFalse();
        assertThat(matchesPath(body, "$.a", "lte", "5")).isFalse();
        assertThat(matchesPath(body, "$", "exists", "true")).isFalse();
    }

    @Test
    void bodyThatIsNotJsonCanStillMatchHeaderRules() {
        String rules = "[{\"header\": \"X-GitHub-Event\", \"op\": \"eq\", \"value\": \"push\"}]";

        assertThat(matches(rules, "not json")).isTrue();
        assertThat(matches(rules, "")).isTrue();
    }

    @Test
    void bodyNestedTooDeeplyToReadIsNotJson() {
        String body = "{\"a\": 1, \"deep\": " + "[".repeat(5000) + "]".repeat(5000) + "}";

        assertThat(matchesPath(body, "$.a", "eq", "1")).isFalse();
    }

    @Test
    void bodyThatIsNotUtf8IsNotJson() {
        byte[] body = {'{', '"', 'a', '"', ':', '"', (byte) 0xff, (byte) 0xfe, '"', '}'};
        FilterRules rules = parse("[{\"path\": \"$.a\", \"op\": \"exists\"}]");

        assertThat(rules.matches(new FilterSubject(HEADERS, body))).isFalse();
    }

    /** The example from the documentation. */
    @Test
    void everyRuleMustMatch() {
        FilterRules rules =
                parse(
                        """
                        [
                          {"path": "$.type", "op": "eq", "value": "invoice.paid"},
                          {"path": "$.data.object.amount", "op": "gte", "value": 1000},
                          {"header": "X-GitHub-Event", "op": "in", "value": ["push", "release"]}
                        ]
                        """);
        String paid = "{\"type\": \"invoice.paid\", \"data\": {\"object\": {\"amount\": 1000}}}";
        String sent = "{\"type\": \"invoice.sent\", \"data\": {\"object\": {\"amount\": 1000}}}";
        String small = "{\"type\": \"invoice.paid\", \"data\": {\"object\": {\"amount\": 999}}}";
        List<Header> issues = List.of(new Header("X-GitHub-Event", "issues"));

        assertThat(rules.matches(new FilterSubject(HEADERS, utf8(paid)))).isTrue();
        assertThat(rules.matches(new FilterSubject(HEADERS, utf8(sent)))).isFalse();
        assertThat(rules.matches(new FilterSubject(HEADERS, utf8(small)))).isFalse();
        assertThat(rules.matches(new FilterSubject(issues, utf8(paid)))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\": 1}", "not json", ""})
    void noRulesMatchEverything(String body) {
        assertThat(matches("[]", body)).isTrue();
        assertThat(matches("null", body)).isTrue();
        assertThat(FilterRules.parse(null).matches(new FilterSubject(List.of(), utf8(body))))
                .isTrue();
        assertThat(FilterRules.matchAll().matches(new FilterSubject(List.of(), utf8(body))))
                .isTrue();
    }

    @Test
    void sameSubjectCanBeCheckedAgainstSeveralRuleSets() {
        FilterSubject subject = new FilterSubject(HEADERS, utf8("{\"type\": \"a\"}"));

        assertThat(
                        parse("[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"a\"}]")
                                .matches(subject))
                .isTrue();
        assertThat(
                        parse("[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"b\"}]")
                                .matches(subject))
                .isFalse();
        assertThat(parse("[{\"path\": \"$.type\", \"op\": \"exists\"}]").matches(subject)).isTrue();
    }

    private static boolean matchesPath(String body, String path, String op, String value) {
        String rules =
                "[{\"path\": \"%s\", \"op\": \"%s\", \"value\": %s}]".formatted(path, op, value);
        return matches(rules, body);
    }

    private static boolean matches(String rules, String body) {
        return parse(rules).matches(new FilterSubject(HEADERS, utf8(body)));
    }

    private static FilterRules parse(String rules) {
        return FilterRules.parse(JsonMapper.shared().readTree(rules));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
