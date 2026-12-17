package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class NamesTests {

    private static final String MISSING = "Give the thing a name.";

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {
                "billing|billing",
                "  billing  |billing",
                "GitHub of the shop|GitHub of the shop",
                "\tci |ci ",
                "x|x",
                "Zahlungen für Köln|Zahlungen für Köln",
            })
    void nameIsTakenWithoutTheSpacesAroundIt(String entered, String taken) {
        assertThat(Names.checked("name", entered, MISSING)).isEqualTo(taken);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "   ", "\t", "\n", " \r\n "})
    void missingNameIsRefusedWithTheWordsOfTheCaller(String entered) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> Names.checked("title", entered, MISSING));

        assertThat(refused).hasMessage(MISSING);
        assertThat(refused.field()).isEqualTo("title");
    }

    @Test
    void nameCanHaveAHundredCharactersAndNoMore() {
        assertThat(Names.MAX).isEqualTo(100);
        assertThat(Names.checked("name", "x".repeat(100), MISSING)).hasSize(100);
        assertThat(Names.checked("name", " " + "x".repeat(100) + " ", MISSING)).hasSize(100);

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> Names.checked("name", "x".repeat(101), MISSING));

        assertThat(refused).hasMessage("The name can have up to 100 characters.");
        assertThat(refused.field()).isEqualTo("name");
    }

    /** A character that takes two places in Java's text still counts as one. */
    @Test
    void lengthOfANameIsCountedInCharactersAsAPersonSeesThem() {
        assertThat(Names.checked("name", "😀".repeat(100), MISSING)).hasSize(200);

        assertThat(
                        catchThrowableOfType(
                                InvalidInputException.class,
                                () -> Names.checked("name", "😀".repeat(101), MISSING)))
                .hasMessage("The name can have up to 100 characters.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"two\nlines", "a\tb", "a\rb", "a\u0000b", "a\u0085b", "a\u001bb"})
    void nameWithAControlCharacterIsRefused(String entered) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> Names.checked("name", entered, MISSING));

        assertThat(refused)
                .hasMessage("The name cannot have line breaks or other control characters.");
        assertThat(refused.field()).isEqualTo("name");
    }

    // A name that something can be without

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "   ", "\t", "\n", " \r\n ", "\u2003"})
    void nothingEnteredIsNoNameWhereAThingCanBeWithoutOne(String entered) {
        assertThat(Names.optional("name", entered)).isNull();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {"billing|billing", "  Orders to billing  |Orders to billing", "x|x"})
    void optionalNameIsTakenWithoutTheSpacesAroundIt(String entered, String taken) {
        assertThat(Names.optional("name", entered)).isEqualTo(taken);
    }

    @Test
    void optionalNameIsCheckedAsEveryName() {
        assertThat(Names.optional("name", "n".repeat(100))).hasSize(100);
        InvalidInputException tooLong =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> Names.optional("label", "n".repeat(101)));
        InvalidInputException twoLines =
                catchThrowableOfType(
                        InvalidInputException.class, () -> Names.optional("label", "two\nlines"));

        assertThat(tooLong).hasMessage("The name can have up to 100 characters.");
        assertThat(tooLong.field()).isEqualTo("label");
        assertThat(twoLines)
                .hasMessage("The name cannot have line breaks or other control characters.");
        assertThat(twoLines.field()).isEqualTo("label");
    }
}
