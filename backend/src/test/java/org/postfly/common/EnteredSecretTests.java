package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The rules for a secret that someone enters. {@code SourceSecretTests} goes through them case by
 * case, for the secret of a source. Here is what differs from field to field.
 */
class EnteredSecretTests {

    private static final String WHEN_EMPTY = "There is nothing in the signing secret.";

    @ParameterizedTest
    @ValueSource(strings = {"a", "sign_correct-horse-battery-staple", "two  spaces", "密钥"})
    void secretIsTakenAsItIs(String secret) {
        assertThat(EnteredSecret.checked("signingSecret", secret, WHEN_EMPTY)).isEqualTo(secret);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void emptySecretIsRefusedWithTheWordsOfItsField(String secret) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> EnteredSecret.checked("signingSecret", secret, WHEN_EMPTY));

        assertThat(refused).hasMessage(WHEN_EMPTY);
        assertThat(refused.field()).isEqualTo("signingSecret");
    }

    @ParameterizedTest
    @ValueSource(strings = {" secret", "secret ", "\tsecret", "secret\n", "se\ncret", "se\u0000t"})
    void secretWithSpacesAroundItOrControlCharactersIsRefusedAsInputOfItsField(String secret) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> EnteredSecret.checked("signingSecret", secret, WHEN_EMPTY));

        assertThat(refused)
                .hasMessage(
                        "The secret cannot start or end with a space, and it cannot have line"
                                + " breaks or other control characters.");
        assertThat(refused.field()).isEqualTo("signingSecret");
    }

    @Test
    void secretCanHaveAThousandCharactersAndNotOneMore() {
        String longest = "s".repeat(1000);

        assertThat(EnteredSecret.MAX).isEqualTo(1000);
        assertThat(EnteredSecret.checked("signingSecret", longest, WHEN_EMPTY)).isEqualTo(longest);
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> EnteredSecret.checked("signingSecret", longest + "s", WHEN_EMPTY));
        assertThat(refused).hasMessage("The secret can have up to 1000 characters.");
        assertThat(refused.field()).isEqualTo("signingSecret");
    }

    @Test
    void refusalDoesNotRepeatTheSecret() {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> EnteredSecret.checked("signingSecret", " do-not-repeat", WHEN_EMPTY));

        assertThat(refused.getMessage()).doesNotContain("do-not-repeat");
    }

    @ParameterizedTest
    @CsvSource({
        "0123456789abcdef, cdef",
        "sign_correct-horse-battery-staple, aple",
        "0123456789abcde密, cde密",
    })
    void secretOfSixteenCharactersOrMoreShowsItsLastFour(String secret, String hint) {
        assertThat(EnteredSecret.hintOf(secret)).isEqualTo(hint);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a", "abcd", "0123456789abcde"})
    void shorterSecretShowsNothing(String secret) {
        assertThat(EnteredSecret.hintOf(secret)).isNull();
    }
}
