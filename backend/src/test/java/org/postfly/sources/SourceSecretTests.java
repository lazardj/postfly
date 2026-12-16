package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.InvalidInputException;

class SourceSecretTests {

    // A secret that Postfly makes

    @Test
    void madeSecretIs43LettersAndDigits() {
        assertThat(SourceSecret.MADE).isEqualTo(43);
        assertThat(SourceSecret.create()).matches("[A-Za-z0-9]{43}");
    }

    @Test
    void noTwoMadeSecretsAreTheSame() {
        Set<String> secrets = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            secrets.add(SourceSecret.create());
        }

        assertThat(secrets).hasSize(1_000);
    }

    @Test
    void madeSecretPassesTheCheckOfAnEnteredOne() {
        String secret = SourceSecret.create();

        assertThat(SourceSecret.checked(secret)).isEqualTo(secret);
    }

    // A secret that someone enters

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a",
                "whsec_postfly_fixture_secret",
                "It's a Secret to Everybody",
                "two  spaces inside",
                "Schlüssel-für-Köln",
                "密钥",
                "sig+/=!\"#$%&'()*,-.:;<>?@[\\]^_`{|}~",
            })
    void secretIsTakenAsItIs(String secret) {
        assertThat(SourceSecret.checked(secret)).isEqualTo(secret);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void emptySecretIsRefused(String secret) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> SourceSecret.checked(secret));

        assertThat(refused)
                .hasMessage(
                        "The secret cannot be empty. For a source without a secret, send null or"
                                + " leave the field out.");
        assertThat(refused.field()).isEqualTo("secret");
    }

    /**
     * A secret is never changed on the way in. One that has a space or a line break around it was
     * most likely pasted that way, and is refused instead.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                " s3cret-value",
                "s3cret-value ",
                "s3cret-value\n",
                "s3cret-value\r\n",
                "\ts3cret-value",
                "\u00a0s3cret-value\u2003",
                " ",
                "\n",
                "s3cret\nvalue",
                "s3cret\tvalue",
                "s3cret\u0000value",
                "s3cret\u0085value",
            })
    void secretWithSpaceAroundItOrWithAControlCharacterIsRefusedAndNotRepeated(String secret) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> SourceSecret.checked(secret));

        assertThat(refused)
                .hasMessage(
                        "The secret cannot start or end with a space, and it cannot have line"
                                + " breaks or other control characters.");
        assertThat(refused.field()).isEqualTo("secret");
        assertThat(refused.getMessage()).doesNotContain("s3cret");
    }

    @Test
    void secretCanHaveAThousandCharactersAndNoMore() {
        assertThat(SourceSecret.MAX).isEqualTo(1000);
        assertThat(SourceSecret.checked("x".repeat(1000))).hasSize(1000);
        assertThat(SourceSecret.checked("😀".repeat(1000))).hasSize(2000);

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> SourceSecret.checked("x".repeat(1001)));

        assertThat(refused).hasMessage("The secret can have up to 1000 characters.");
        assertThat(refused.field()).isEqualTo("secret");
    }

    // The end of a secret, to recognize it by

    @ParameterizedTest
    @CsvSource({
        "whsec_postfly_fixture_secret, cret",
        "0123456789abcdef, cdef",
        "0123456789abcdefg, defg",
        "'sixteen with  end', ' end'",
    })
    void hintIsTheLastFourCharactersOfASecret(String secret, String hint) {
        assertThat(SourceSecret.hintOf(secret)).isEqualTo(hint);
    }

    /** What is shown is never more than a quarter of the secret. */
    @ParameterizedTest
    @ValueSource(strings = {"", "a", "abcd", "It's a secret", "0123456789abcde"})
    void secretOfFewerThanSixteenCharactersShowsNothing(String secret) {
        assertThat(SourceSecret.SHORTEST_THAT_SHOWS).isEqualTo(16);
        assertThat(SourceSecret.hintOf(secret)).isNull();
    }

    @Test
    void hintOfAMadeSecretIsItsEnd() {
        String secret = SourceSecret.create();

        assertThat(SourceSecret.hintOf(secret)).hasSize(4).isEqualTo(secret.substring(39));
    }

    /** A character that takes two places in Java's text is shown whole or not at all. */
    @Test
    void hintCountsCharactersAsAPersonSeesThem() {
        assertThat(SourceSecret.hintOf("0123456789ab" + "😀🔑😀🔑")).isEqualTo("😀🔑😀🔑");
        assertThat(SourceSecret.hintOf("😀".repeat(15))).isNull();
        assertThat(SourceSecret.hintOf("0123456789abc" + "😀xy")).isEqualTo("c😀xy");
    }
}
