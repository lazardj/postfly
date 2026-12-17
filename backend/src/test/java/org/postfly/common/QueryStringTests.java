package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class QueryStringTests {

    // What a query string has

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"&", "&&", "&&&&"})
    void urlWithoutAQueryStringOrWithAnEmptyOneHasNoParameters(String query) {
        assertThat(QueryString.parse(query)).isEmpty();
    }

    @Test
    void parametersAreReadInTheOrderInWhichTheyWereSent() {
        Map<String, List<String>> parameters = QueryString.parse("source=a&limit=5&q=paid");

        assertThat(parameters)
                .containsExactly(
                        Map.entry("source", List.of("a")),
                        Map.entry("limit", List.of("5")),
                        Map.entry("q", List.of("paid")));
    }

    @Test
    void parameterThatIsThereMoreThanOnceHasEveryOneOfItsValues() {
        assertThat(QueryString.parse("limit=1&q=x&limit=2&limit=1"))
                .containsExactly(
                        Map.entry("limit", List.of("1", "2", "1")), Map.entry("q", List.of("x")));
    }

    /** A name without a value is a parameter with an empty one, and not a missing one. */
    @ParameterizedTest
    @ValueSource(strings = {"q", "q=", "a=1&q", "q&a=1", "q=&a=1"})
    void nameWithoutAValueHasAnEmptyOne(String query) {
        assertThat(QueryString.parse(query)).containsEntry("q", List.of(""));
    }

    @Test
    void nothingBetweenTwoSignsIsNoParameter() {
        assertThat(QueryString.parse("&&a=1&&&b=2&"))
                .containsExactly(Map.entry("a", List.of("1")), Map.entry("b", List.of("2")));
    }

    /** The first sign ends the name. What follows is the value, with the signs that it has. */
    @Test
    void valueCanHaveAnEqualsSign() {
        assertThat(QueryString.parse("cursor=abc==&a=b=c"))
                .containsExactly(
                        Map.entry("cursor", List.of("abc==")), Map.entry("a", List.of("b=c")));
    }

    // How a name and a value are written

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "q=a+b              | a b",
                "q=a%20b            | a b",
                "q=+                | ' '",
                "q=%2B              | +",
                "q=%26%3D%25        | &=%",
                "q=%C3%A9           | é",
                "q=%c3%a9           | é",
                "q=%E2%82%AC5       | €5",
                "q=%F0%9F%98%80     | 😀",
                "q=Bearer%20abc.def | Bearer abc.def",
                "q=a~b-c_d.e*f      | a~b-c_d.e*f",
                "q=a/b?c:d@e        | a/b?c:d@e",
                "%71=x              | x",
            })
    void nameAndValueAreReadAsAFormWritesThem(String query, String value) {
        assertThat(QueryString.parse(query)).containsExactly(Map.entry("q", List.of(value)));
    }

    @Test
    void nameIsDecodedLikeAValue() {
        assertThat(QueryString.parse("a+b=1&n%C3%A4me=2&x%5B%5D=3"))
                .containsOnlyKeys("a b", "näme", "x[]");
    }

    /** It is read. Whoever takes the value decides whether it can be used. */
    @Test
    void characterThatNoTextOfTheDatabaseCanHaveIsReadAsItIs() {
        assertThat(QueryString.parse("q=a%00b").get("q")).containsExactly("a\u0000b");
        assertThat(QueryString.parse("q=a%0Ab%09c").get("q")).containsExactly("a\nb\tc");
    }

    // What cannot be read

    @ParameterizedTest
    @ValueSource(
            strings = {
                // No two hex digits behind the sign
                "q=%zz",
                "q=%",
                "q=%4",
                "q=abc%",
                "q=abc%4",
                "q=%1g",
                "q=%g1",
                "q=%-1",
                "q=%+1",
                "q=% 1",
                "q=%%41",
                "q=%１２",
                "%zz=1",
                "a%=1",
                "a%4=1",
                "a=1&q=%zz",
                "q=%zz&a=1",
                // Bytes that are no UTF-8
                "q=%ff",
                "q=%80",
                "q=%c3",
                "q=%c3%28",
                "q=%e2%82",
                "q=%c0%af",
                "q=%ed%a0%80",
                "q=%f8%88%80%80%80",
                "n%ff=1",
                // A character that a URL cannot have
                "q=é",
                "q=Ł",
                "q=aŁb",
                "näme=1",
                // A value without a name
                "=5",
                "=",
                "a=1&=5",
                "=5&a=1",
            })
    void queryStringThatIsNotWrittenAsAUrlHasItIsRefusedAsAWhole(String query) {
        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> QueryString.parse(query));

        assertThat(refused).as(query).isNotNull();
        assertThat(refused).hasMessage(QueryString.UNREADABLE_MESSAGE);
        assertThat(refused.field()).as("the problem is in no one parameter").isNull();
    }

    /** A value can be what someone searches for, and an answer and the log repeat the message. */
    @Test
    void refusalRepeatsNothingOfTheQueryString() {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> QueryString.parse("q=sk_live_secret%zz&token=sk_live_other"));

        assertThat(refused.getMessage())
                .doesNotContain("sk_live")
                .doesNotContain("token")
                .doesNotContain("%zz");
        assertThat(refused.getCause()).isNull();
    }

    /** The server counts parameters and fails at 1,000. Nothing here does. */
    @Test
    void queryStringCanHaveAsManyParametersAsFitIntoIt() {
        String query = String.join("&", Collections.nCopies(5000, "a=1"));

        assertThat(QueryString.parse(query).get("a")).hasSize(5000);
    }
}
