package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class HeadersConverterTests {

    private final HeadersConverter converter = new HeadersConverter();

    @Test
    void headersAreStoredAsAListOfNameAndValuePairs() {
        List<Header> headers =
                List.of(new Header("X-B", "2"), new Header("x-a", ""), new Header("X-B", "3"));

        assertThat(converter.convertToDatabaseColumn(headers))
                .isEqualTo("[[\"X-B\",\"2\"],[\"x-a\",\"\"],[\"X-B\",\"3\"]]");
    }

    @Test
    void storedHeadersAreReadInTheirOrderWithTheirCaseAndRepeats() {
        assertThat(
                        converter.convertToEntityAttribute(
                                "[[\"X-B\", \"2\"], [\"x-a\", \"\"], [\"X-B\", \"3\"]]"))
                .containsExactly(
                        new Header("X-B", "2"), new Header("x-a", ""), new Header("X-B", "3"));
    }

    @Test
    void quotesAndOtherLettersSurviveTheRoundTrip() {
        List<Header> headers =
                List.of(
                        new Header("X-Quotes", "say \"hi\" \\ back"),
                        new Header("X-Latin", "café"));

        assertThat(converter.convertToEntityAttribute(converter.convertToDatabaseColumn(headers)))
                .isEqualTo(headers);
    }

    @Test
    void noHeadersAreStoredAsAnEmptyListAndNotAsNull() {
        assertThat(converter.convertToDatabaseColumn(List.of())).isEqualTo("[]");
        assertThat(converter.convertToEntityAttribute("[]")).isEmpty();
    }

    @Test
    void nothingIsStoredAsSqlNullAndReadAsNothing() {
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }

    @Test
    void headersThatWereReadCannotBeChanged() {
        List<Header> headers = converter.convertToEntityAttribute("[[\"X-A\", \"1\"]]");

        assertThatThrownBy(() -> headers.add(new Header("X-B", "2")))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
