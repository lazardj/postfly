package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class HeaderTests {

    @Test
    void toStringLeavesOutTheValue() {
        Header header = new Header("Authorization", "Bearer tok_s3cret");

        assertThat(header.toString()).isEqualTo("Header[Authorization]").doesNotContain("tok_");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "X-Signature",
                "x",
                "Stripe-Signature",
                "X-Hub-Signature-256",
                "webhook_id",
                "X.Custom~Header!1",
                "#$%&'*+^`|",
            })
    void textOfTheCharactersThatHttpAllowsCanBeTheNameOfAHeader(String text) {
        assertThat(Header.isName(text)).isTrue();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                " ",
                " X-Signature",
                "X-Signature ",
                "X Signature",
                "X-Signature:",
                "X-Signature: abc",
                "X-Signature\n",
                "X-Sig\r\nInjected: 1",
                "X\tY",
                "X\u0000",
                "Überschrift",
                "X(1)",
                "X/Y",
                "X@Y",
                "X\"Y",
                "X,Y",
                "X;Y",
                "X=Y",
                "[X]",
                "{X}",
                "X<Y>",
                "X?",
                "X\\Y",
            })
    void otherTextCannotBeTheNameOfAHeader(String text) {
        assertThat(Header.isName(text)).isFalse();
    }

    @Test
    void nameOfAHeaderCanHaveAHundredCharactersAndNoMore() {
        assertThat(Header.NAME_MAX).isEqualTo(100);
        assertThat(Header.isName("x".repeat(100))).isTrue();
        assertThat(Header.isName("x".repeat(101))).isFalse();
    }

    @Test
    void headersAreEqualByNameAndValue() {
        assertThat(new Header("X-A", "1"))
                .isEqualTo(new Header("X-A", "1"))
                .isNotEqualTo(new Header("x-a", "1"))
                .isNotEqualTo(new Header("X-A", "2"));
    }
}
