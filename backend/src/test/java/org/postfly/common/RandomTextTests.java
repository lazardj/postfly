package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RandomTextTests {

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 16, 43, 500})
    void textHasTheLengthThatWasAskedFor(int length) {
        assertThat(RandomText.lettersAndDigits(length)).hasSize(length);
    }

    @Test
    void textHasLettersAndDigitsOnly() {
        assertThat(RandomText.lettersAndDigits(5_000)).matches("[A-Za-z0-9]+");
    }

    /**
     * 62 symbols. In 20,000 characters, the chance that one of them never comes up by accident is
     * one in more than 10 to the power of 130.
     */
    @Test
    void everyLetterAndEveryDigitComesUp() {
        Set<Integer> seen =
                RandomText.lettersAndDigits(20_000).chars().boxed().collect(Collectors.toSet());

        assertThat(seen).hasSize(62);
    }

    @Test
    void noTwoTextsAreTheSame() {
        Set<String> texts = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            texts.add(RandomText.lettersAndDigits(43));
        }

        assertThat(texts).hasSize(1_000);
    }
}
