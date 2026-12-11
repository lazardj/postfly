package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class EncryptionKeyTests {

    @Test
    void readsABase64KeyOf32Bytes() {
        byte[] bytes = new byte[32];
        bytes[0] = 42;
        bytes[31] = -1;

        SecretKey key = EncryptionKey.parse(Base64.getEncoder().encodeToString(bytes));

        assertThat(key.getAlgorithm()).isEqualTo("AES");
        assertThat(key.getEncoded()).isEqualTo(bytes);
    }

    @Test
    void ignoresSurroundingWhitespace() {
        String base64 = base64OfLength(32);

        assertThat(EncryptionKey.parse("  " + base64 + "\n").getEncoded()).hasSize(32);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\n"})
    void rejectsAMissingKey(String value) {
        assertThatThrownBy(() -> EncryptionKey.parse(value))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage("POSTFLY_ENCRYPTION_KEY is not set.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64!", "my-secret-passphrase", "a", "===="})
    void rejectsAKeyThatIsNotBase64(String value) {
        assertThatThrownBy(() -> EncryptionKey.parse(value))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage("POSTFLY_ENCRYPTION_KEY is not valid Base64.")
                .hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 16, 24, 31, 33, 64})
    void rejectsAKeyOfTheWrongLength(int length) {
        String base64 = base64OfLength(length);

        assertThatThrownBy(() -> EncryptionKey.parse(base64))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage(
                        "POSTFLY_ENCRYPTION_KEY must be the Base64 form of exactly 32 bytes, but"
                                + " it decodes to "
                                + length
                                + ".")
                .message()
                .doesNotContain(base64);
    }

    private static String base64OfLength(int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i + 1);
        }
        return Base64.getEncoder().encodeToString(bytes);
    }
}
