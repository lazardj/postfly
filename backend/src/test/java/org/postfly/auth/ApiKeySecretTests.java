package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ApiKeySecretTests {

    private static final String KEY = "pf_" + "aB3".repeat(14) + "z";

    @Test
    void keyIsPfAndFortyThreeLettersAndDigits() {
        String key = ApiKeySecret.create();

        assertThat(key).matches("pf_[A-Za-z0-9]{43}").hasSize(46);
        assertThat(ApiKeySecret.hasTheForm(key)).isTrue();
    }

    @Test
    void noTwoKeysAreTheSame() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            keys.add(ApiKeySecret.create());
        }

        assertThat(keys).hasSize(1000);
    }

    /** Every one of the 62 turns up among 43,000 characters, unless one can never be picked. */
    @Test
    void everyLetterAndDigitCanBePartOfAKey() {
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            ApiKeySecret.create().substring(3).chars().forEach(seen::add);
        }

        assertThat(seen).hasSize(62);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                "pf_",
                // One character short, and one too many.
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3",
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3zz",
                // Another start.
                "PF_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3z",
                "pk_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3z",
                "aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3z",
                // Characters that no key has.
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3-",
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3_",
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3é",
                "pf_aB3aB3aB3aB3aB3aB3aB3 B3aB3aB3aB3aB3aB3aB3z",
                // Something around it.
                " pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3z",
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3z\n",
            })
    void textOfAnotherFormIsNoKey(String text) {
        assertThat(ApiKeySecret.hasTheForm(text)).isFalse();
    }

    @Test
    void textOfTheFormIsAKey() {
        assertThat(ApiKeySecret.hasTheForm(KEY)).isTrue();
    }

    /** Eight of the 43 random characters: enough to tell keys apart, far too few to guess one. */
    @Test
    void prefixIsTheStartOfTheKeyWithEightOfItsRandomCharacters() {
        assertThat(ApiKeySecret.prefixOf(KEY)).isEqualTo("pf_aB3aB3aB");
        assertThat(ApiKeySecret.prefixOf(ApiKeySecret.create())).hasSize(11).startsWith("pf_");
    }

    @Test
    void keyIsStoredAsItsSha256HashInHex() throws Exception {
        byte[] sha256 =
                MessageDigest.getInstance("SHA-256").digest(KEY.getBytes(StandardCharsets.UTF_8));

        assertThat(ApiKeySecret.hash(KEY)).isEqualTo(HexFormat.of().formatHex(sha256)).hasSize(64);
    }
}
