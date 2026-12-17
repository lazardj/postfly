package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.util.HexFormat;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class KeyCheckTests {

    /** The bytes 1 to 32. */
    private static final SecretKey KEY = new SecretKeySpec(bytesFrom(1), "AES");

    /**
     * Worked out outside Postfly: HMAC-SHA256 of the text {@code postfly-key-check-v1} with the
     * bytes 1 to 32 as the key. If this changes, every database that there is refuses its key.
     */
    @Test
    void checkIsTheHmacOfAFixedTextWithTheKey() {
        assertThat(KeyCheck.of(KEY))
                .isEqualTo("465d41b554ea9f1edf2802fda86821a108451a030f5fc5a62fb2d834d0ac0ca5");
    }

    @Test
    void rowOfTheCheckHasItsName() {
        assertThat(KeyCheck.NAME).isEqualTo("encryption_key_check");
    }

    @Test
    void keyHasTheSameCheckEveryTime() {
        assertThat(KeyCheck.of(KEY)).isEqualTo(KeyCheck.of(new SecretKeySpec(bytesFrom(1), "AES")));
    }

    @Test
    void anotherKeyHasAnotherCheck() {
        SecretKey other = new SecretKeySpec(bytesFrom(2), "AES");

        assertThat(KeyCheck.of(other)).isNotEqualTo(KeyCheck.of(KEY));
    }

    @Test
    void checkFitsItsKeyAndNoOtherOne() {
        SecretKey other = EncryptionKey.generate(new SecureRandom());

        assertThat(KeyCheck.matches(KeyCheck.of(KEY), KEY)).isTrue();
        assertThat(KeyCheck.matches(KeyCheck.of(other), KEY)).isFalse();
        assertThat(KeyCheck.matches("", KEY)).isFalse();
        assertThat(KeyCheck.matches("not a check", KEY)).isFalse();
    }

    @Test
    void checkDoesNotHaveTheKey() {
        String check = KeyCheck.of(KEY);

        assertThat(check)
                .doesNotContain(HexFormat.of().formatHex(KEY.getEncoded()))
                .doesNotContain(EncryptionKey.base64(KEY));
    }

    @Test
    void takingTheCheckLeavesTheKeyAsItIs() {
        byte[] before = KEY.getEncoded();

        KeyCheck.of(KEY);

        assertThat(KEY.getEncoded()).isEqualTo(before);
    }

    private static byte[] bytesFrom(int first) {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (first + i);
        }
        return bytes;
    }
}
