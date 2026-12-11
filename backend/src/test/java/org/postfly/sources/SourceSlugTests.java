package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SourceSlugTests {

    @ParameterizedTest
    @ValueSource(strings = {"abc", "stripe-live", "a1b2c3", "123", "github-webhooks-2"})
    void acceptsLowercaseLettersDigitsAndHyphens(String slug) {
        assertThat(SourceSlug.isValid(slug)).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                "ab",
                "Stripe",
                "has space",
                "under_score",
                "dot.ted",
                "a/b",
                "ünï",
                "abc\n",
                " abc",
                "abc?x=1"
            })
    void rejectsEverythingElse(String slug) {
        assertThat(SourceSlug.isValid(slug)).isFalse();
    }

    @Test
    void acceptsUpTo64Characters() {
        assertThat(SourceSlug.isValid("a".repeat(64))).isTrue();
        assertThat(SourceSlug.isValid("a".repeat(65))).isFalse();
    }
}
