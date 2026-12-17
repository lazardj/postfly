package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class SessionTokenTests {

    @Test
    void tokenIs256RandomBitsInLettersThatACookieCanCarry() {
        String token = SessionToken.create();

        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(Base64.getUrlDecoder().decode(token)).hasSize(32);
        assertThat(SessionToken.hasTheForm(token)).isTrue();
    }

    @Test
    void everyTokenIsDifferent() {
        Set<String> tokens = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            tokens.add(SessionToken.create());
        }

        assertThat(tokens).hasSize(1000);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "short",
                // One letter too few and one too many.
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                // The letters of the other Base64, padding, a space, a line break.
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA+",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "AAAAAAAAAAAAAAAAAAAAA AAAAAAAAAAAAAAAAAAAAA",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\n",
                "ÄAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            })
    void whatIsNotOfTheFormOfATokenIsNotLookedUp(String text) {
        assertThat(SessionToken.hasTheForm(text)).isFalse();
    }

    @Test
    void hashIsSha256InHex() {
        assertThat(SessionToken.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void hashOfATokenIsNotTheTokenAndIsTheSameEveryTime() {
        String token = SessionToken.create();
        String other = SessionToken.create();

        assertThat(SessionToken.hash(token))
                .matches("[0-9a-f]{64}")
                .isEqualTo(SessionToken.hash(token))
                .isNotEqualTo(SessionToken.hash(other))
                .doesNotContain(token);
    }
}
