package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class QueryParamsTests {

    private static final Set<String> TAKEN = Set.of("source", "q", "from", "limit");

    private static final String NOT_TAKEN =
            "The request has a parameter that this URL does not take. It takes: from, limit, q,"
                    + " source.";

    // The parameters that a URL takes

    @Test
    void requestWithoutParametersHasNone() {
        QueryParams params = QueryParams.of(new MockHttpServletRequest(), TAKEN);

        assertThat(params.has("source")).isFalse();
        assertThat(params.raw("source")).isNull();
        assertThat(params.text("q", 10)).isNull();
        assertThat(params.id("source")).isNull();
        assertThat(params.time("from")).isNull();
        assertThat(params.wholeNumber("limit", 1, 10)).isNull();
    }

    @Test
    void parametersThatTheUrlTakesAreRead() {
        QueryParams params = params("q", "paid", "limit", "5");

        assertThat(params.has("q")).isTrue();
        assertThat(params.has("limit")).isTrue();
        assertThat(params.has("source")).isFalse();
        assertThat(params.raw("q")).isEqualTo("paid");
        assertThat(params.wholeNumber("limit", 1, 10)).isEqualTo(5);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sources", "Source", "SOURCE", "page", "a.b-c_d", "x"})
    void parameterThatTheUrlDoesNotTakeIsRefusedByItsName(String name) {
        InvalidInputException refused = refused("source", "a", name, "b");

        assertThat(refused.field()).isEqualTo(name);
        assertThat(refused).hasMessage(NOT_TAKEN);
    }

    /** A request can call a parameter anything. What is not a plain name is not repeated. */
    @ParameterizedTest
    @ValueSource(strings = {"<script>", "a b", "näme", "", "a\nb", "source[]"})
    void nameThatIsNotPlainIsNotRepeated(String name) {
        InvalidInputException refused = refused(name, "b");

        assertThat(refused.field()).isNull();
        assertThat(refused).hasMessage(NOT_TAKEN);
    }

    @Test
    void veryLongNameIsNotRepeated() {
        InvalidInputException refused = refused("a".repeat(500), "b");

        assertThat(refused.field()).isNull();
        assertThat(refused).hasMessage(NOT_TAKEN);
    }

    @Test
    void parameterCanBeThereOnce() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("source", "a", "b");

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> QueryParams.of(request, TAKEN));

        assertThat(refused.field()).isEqualTo("source");
        assertThat(refused).hasMessage("The request can have source once.");
    }

    @Test
    void sameValueTwiceIsRefusedToo() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("limit", "5", "5");

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> QueryParams.of(request, TAKEN));

        assertThat(refused).hasMessage("The request can have limit once.");
    }

    @Test
    void parameterThatTheUrlDoesNotTakeIsRefusedAsThatAlsoWhenItIsThereTwice() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("page", "1", "2");

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> QueryParams.of(request, TAKEN));

        assertThat(refused.field()).isEqualTo("page");
        assertThat(refused).hasMessage(NOT_TAKEN);
    }

    // Text

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            value = {
                "paid | paid",
                "\" paid \" | paid",
                "\"two words\" | two words",
                "\"  two  words  \" | two  words",
                "Paid | Paid",
            })
    void textIsReadWithoutTheSpacesAroundIt(String given, String read) {
        assertThat(params("q", given).text("q", 10)).isEqualTo(read);
    }

    @Test
    void tabsAndLineBreaksAroundATextAreLeftOutToo() {
        assertThat(params("q", "\tpaid\r\n").text("q", 10)).isEqualTo("paid");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t", "\n"})
    void emptyTextIsRefused(String given) {
        QueryParams params = params("q", given);

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> params.text("q", 10));

        assertThat(refused.field()).isEqualTo("q");
        assertThat(refused).hasMessage("The value of q cannot be empty.");
    }

    /** PostgreSQL keeps no text with this character, and fails when it is asked for one. */
    @ParameterizedTest
    @ValueSource(strings = {"\u0000", "a\u0000b", "\u0000paid", "paid\u0000", " paid \u0000 "})
    void textWithANulCharacterIsRefused(String given) {
        QueryParams params = params("q", given);

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> params.text("q", 10));

        assertThat(refused.field()).isEqualTo("q");
        assertThat(refused).hasMessage("The value of q cannot have a NUL character.");
    }

    /** Only that one: a value that is kept can have a tab in it. */
    @Test
    void textCanHaveOtherControlCharactersInside() {
        assertThat(params("q", "a\tb\u0001c\u007fd").text("q", 10)).isEqualTo("a\tb\u0001c\u007fd");
    }

    @Test
    void textCanHaveAsManyCharactersAsItsLimitAndNotOneMore() {
        // Characters that take two chars each, so that it shows what is counted.
        String five = "😀".repeat(5);

        assertThat(params("q", five).text("q", 5)).isEqualTo(five);
        assertThat(params("q", " " + five + " ").text("q", 5))
                .as("the spaces around it do not count")
                .isEqualTo(five);
        QueryParams tooLong = params("q", five + "a");
        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> tooLong.text("q", 5));
        assertThat(refused.field()).isEqualTo("q");
        assertThat(refused).hasMessage("The value of q can have up to 5 characters.");
    }

    // Ids

    @Test
    void idIsReadInSmallLettersAndInCapitals() {
        UUID id = UUID.fromString("0193a6b2-7c1e-7000-8000-00000000000a");

        assertThat(params("source", "0193a6b2-7c1e-7000-8000-00000000000a").id("source"))
                .isEqualTo(id);
        assertThat(params("source", "0193A6B2-7C1E-7000-8000-00000000000A").id("source"))
                .isEqualTo(id);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "orders",
                "1",
                "0193a6b2",
                "0193a6b2-7c1e-7000-8000",
                "0193a6b27c1e7000800000000000000a",
                " 0193a6b2-7c1e-7000-8000-00000000000a",
                "0193a6b2-7c1e-7000-8000-00000000000a ",
                "0193a6b2-7c1e-7000-8000-00000000000g",
                "null"
            })
    void valueThatIsNoIdIsRefused(String given) {
        QueryParams params = params("source", given);

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> params.id("source"));

        assertThat(refused.field()).isEqualTo("source");
        assertThat(refused).hasMessage("The value of source must be an id.");
    }

    // Times

    @ParameterizedTest
    @CsvSource({
        "2026-01-31T12:00:00Z, 2026-01-31T12:00:00Z",
        "2026-01-31T12:00:00.123456Z, 2026-01-31T12:00:00.123456Z",
        "2026-01-31T13:00:00+01:00, 2026-01-31T12:00:00Z",
        "2026-01-31T07:00:00-05:00, 2026-01-31T12:00:00Z",
        "2026-01-31T17:30:00+05:30, 2026-01-31T12:00:00Z",
        "0001-01-01T00:00:00Z, 0001-01-01T00:00:00Z",
        "9999-12-31T23:59:59Z, 9999-12-31T23:59:59Z",
        "9999-12-31T23:59:59.999999999Z, 9999-12-31T23:59:59.999999999Z",
    })
    void timeIsReadWithItsTimeZone(String given, String moment) {
        assertThat(params("from", given).time("from")).isEqualTo(Instant.parse(moment));
    }

    /** A plus sign that was not written as %2B arrives as a space. */
    @Test
    void spaceWhereTheSignOfTheTimeZoneGoesIsReadAsPlus() {
        assertThat(params("from", "2026-01-31T13:00:00 01:00").time("from"))
                .isEqualTo(Instant.parse("2026-01-31T12:00:00Z"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "now",
                "today",
                "2026-01-31",
                "2026-01-31T12:00:00",
                "2026-01-31 12:00:00Z",
                "2026-01-31T12:00:00 Z",
                "2026-01-31T12:00:00Z ",
                "2026-01-31T12:00:00  01:00",
                "2026-02-30T12:00:00Z",
                "2026-01-31T25:00:00Z",
                "2026-01-31T12:00:00+25:00",
                "2026-01-31T12:00:00[Europe/Berlin]",
                "1769860800",
                "1769860800000",
                "12:00:00Z",
                "0000-12-31T23:59:59Z",
                "-0001-01-01T00:00:00Z",
                "+10000-01-01T00:00:00Z",
                "+1000000000-01-01T00:00:00Z"
            })
    void valueThatIsNoTimeWithItsTimeZoneIsRefused(String given) {
        QueryParams params = params("from", given);

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> params.time("from"));

        assertThat(refused.field()).isEqualTo("from");
        assertThat(refused)
                .hasMessage(
                        "The value of from must be a time with its time zone, such as"
                                + " 2026-01-31T12:00:00Z.");
    }

    /** The message shows a time. It must be one that is taken. */
    @Test
    void timeThatTheRefusalShowsIsTaken() {
        assertThat(params("from", "2026-01-31T12:00:00Z").time("from")).isNotNull();
    }

    // Whole numbers

    @ParameterizedTest
    @CsvSource({"1, 1", "50, 50", "200, 200", "007, 7", "0200, 200"})
    void wholeNumberIsRead(String given, int number) {
        assertThat(params("limit", given).wholeNumber("limit", 1, 200)).isEqualTo(number);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "0",
                "201",
                "-1",
                "+5",
                " 5",
                "5 ",
                "5.0",
                "5,0",
                "5e1",
                "0x10",
                "five",
                "٥",
                "999999999",
                "9999999999",
                "99999999999999999999",
                "2147483648",
                "4294967297"
            })
    void valueThatIsNoWholeNumberOfTheRangeIsRefused(String given) {
        QueryParams params = params("limit", given);

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> params.wholeNumber("limit", 1, 200));

        assertThat(refused.field()).isEqualTo("limit");
        assertThat(refused).hasMessage("The value of limit must be a whole number from 1 to 200.");
    }

    @Test
    void rangeOfAWholeNumberHasItsEnds() {
        assertThat(params("limit", "0").wholeNumber("limit", 0, 0)).isZero();
        assertThat(params("limit", "999999999").wholeNumber("limit", 0, Integer.MAX_VALUE))
                .isEqualTo(999_999_999);
    }

    // A parameter without a value

    /** {@code ?q} and {@code ?q=} ask for the same thing: a search for nothing. */
    @Test
    void parameterWithoutAValueIsThereWithAnEmptyOne() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("q", (String) null);
        request.addParameter("source", (String) null);
        request.addParameter("limit", (String) null);
        request.addParameter("from", (String) null);

        QueryParams params = QueryParams.of(request, TAKEN);

        assertThat(params.has("q")).isTrue();
        assertThat(params.raw("q")).isEmpty();
        assertThat(catchThrowableOfType(InvalidInputException.class, () -> params.text("q", 10)))
                .hasMessage("The value of q cannot be empty.");
        assertThat(catchThrowableOfType(InvalidInputException.class, () -> params.id("source")))
                .hasMessage("The value of source must be an id.");
        assertThat(
                        catchThrowableOfType(
                                InvalidInputException.class,
                                () -> params.wholeNumber("limit", 1, 10)))
                .hasMessage("The value of limit must be a whole number from 1 to 10.");
        assertThat(catchThrowableOfType(InvalidInputException.class, () -> params.time("from")))
                .isNotNull();
    }

    // Values as they were sent

    @ParameterizedTest
    @ValueSource(strings = {"", " ", " paid ", "PAID", "a,b"})
    void rawValueIsTheValueAsItWasSent(String given) {
        assertThat(params("q", given).raw("q")).isEqualTo(given);
    }

    // The log

    @Test
    void toStringHasTheNamesAndNoValue() {
        QueryParams params = params("q", "what-someone-searches-for", "limit", "5");

        assertThat(params).hasToString("QueryParams[limit, q]");
    }

    // A URL that takes no parameters

    @Test
    void requestWithoutParametersIsWhatAUrlThatTakesNoneExpects() {
        assertThatCode(() -> QueryParams.takesNone(request())).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"destination", "limit", "x", "a.b-c_d"})
    void parameterIsRefusedByItsNameWhereTheUrlTakesNone(String name) {
        InvalidInputException refused = refusedAll(name, "5");

        assertThat(refused.field()).isEqualTo(name);
        assertThat(refused).hasMessage("This URL takes no parameters.");
    }

    @Test
    void parameterWithoutAValueIsRefusedWhereTheUrlTakesNone() {
        InvalidInputException refused = refusedAll("limit", "");

        assertThat(refused.field()).isEqualTo("limit");
        assertThat(refused).hasMessage("This URL takes no parameters.");
    }

    /** So that the same request is answered the same, whatever order its parameters come in. */
    @Test
    void ofSeveralParametersTheFirstByTheAlphabetIsNamedWhereTheUrlTakesNone() {
        assertThat(refusedAll("state", "FAILED", "limit", "5", "q", "x").field())
                .isEqualTo("limit");
        assertThat(refusedAll("limit", "5", "q", "x", "state", "FAILED").field())
                .isEqualTo("limit");
    }

    @ParameterizedTest
    @ValueSource(strings = {"<script>", "a b", "näme", "", "a\nb", "source[]"})
    void nameThatIsNotPlainIsNotRepeatedWhereTheUrlTakesNone(String name) {
        InvalidInputException refused = refusedAll(name, "b");

        assertThat(refused.field()).isNull();
        assertThat(refused).hasMessage("This URL takes no parameters.");
    }

    // Helpers

    private static InvalidInputException refusedAll(String... namesAndValues) {
        MockHttpServletRequest request = request(namesAndValues);
        return catchThrowableOfType(
                InvalidInputException.class, () -> QueryParams.takesNone(request));
    }

    /**
     * @param namesAndValues names and values in turn
     */
    private static QueryParams params(String... namesAndValues) {
        return QueryParams.of(request(namesAndValues), TAKEN);
    }

    private static InvalidInputException refused(String... namesAndValues) {
        MockHttpServletRequest request = request(namesAndValues);
        return catchThrowableOfType(
                InvalidInputException.class, () -> QueryParams.of(request, TAKEN));
    }

    private static MockHttpServletRequest request(String... namesAndValues) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            request.addParameter(namesAndValues[i], namesAndValues[i + 1]);
        }
        return request;
    }
}
