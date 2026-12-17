package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class EncryptionKeyTests {

    private static final String WHAT = "The key of the test";
    private static final String ACTION = "Do this about it.";

    @Test
    void readsABase64KeyOf32Bytes() {
        byte[] bytes = new byte[32];
        bytes[0] = 42;
        bytes[31] = -1;

        SecretKey key = parse(Base64.getEncoder().encodeToString(bytes));

        assertThat(key.getAlgorithm()).isEqualTo("AES");
        assertThat(key.getEncoded()).isEqualTo(bytes);
    }

    @Test
    void ignoresSurroundingWhitespace() {
        String base64 = base64OfLength(32);

        assertThat(parse("  " + base64 + "\n").getEncoded()).hasSize(32);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\n"})
    void rejectsAnEmptyText(String value) {
        assertThatThrownBy(() -> parse(value))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage("The key of the test is empty.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64!", "my-secret-passphrase", "a", "===="})
    void rejectsAKeyThatIsNotBase64(String value) {
        assertThatThrownBy(() -> parse(value))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage("The key of the test is not valid Base64.")
                .hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 16, 24, 31, 33, 64})
    void rejectsAKeyOfTheWrongLength(int length) {
        String base64 = base64OfLength(length);

        assertThatThrownBy(() -> parse(base64))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage(
                        "The key of the test must be the Base64 form of exactly 32 bytes, but it"
                                + " decodes to "
                                + length
                                + ".")
                .message()
                .doesNotContain(base64);
    }

    @Test
    void refusalSaysWhatToDoAboutIt() {
        assertThatThrownBy(() -> parse("not base64!"))
                .isInstanceOfSatisfying(
                        InvalidEncryptionKeyException.class,
                        refusal -> assertThat(refusal.getAction()).isEqualTo(ACTION));
    }

    @Test
    void makesAKeyOf32RandomBytes() {
        SecureRandom random = new SecureRandom();

        SecretKey one = EncryptionKey.generate(random);
        SecretKey other = EncryptionKey.generate(random);

        assertThat(one.getAlgorithm()).isEqualTo("AES");
        assertThat(one.getEncoded()).hasSize(32).isNotEqualTo(new byte[32]);
        assertThat(other.getEncoded()).isNotEqualTo(one.getEncoded());
    }

    @Test
    void writtenFormOfAKeyIsReadBackAsTheSameKey() {
        SecretKey key = EncryptionKey.generate(new SecureRandom());

        String written = EncryptionKey.base64(key);

        assertThat(written).hasSize(44).matches("[A-Za-z0-9+/]{43}=");
        assertThat(parse(written)).isEqualTo(key);
    }

    /** The form that {@code openssl rand -base64 32} prints, with {@code +} and {@code /}. */
    @Test
    void writtenFormIsBase64WithItsOwnAlphabet() {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) 0xFB);

        String written = EncryptionKey.base64(new SecretKeySpec(bytes, "AES"));

        assertThat(written).isEqualTo("+/v7+/v7+/v7+/v7+/v7+/v7+/v7+/v7+/v7+/v7+/s=");
        assertThat(parse(written).getEncoded()).isEqualTo(bytes);
    }

    private static SecretKey parse(String base64) {
        return EncryptionKey.parse(base64, WHAT, ACTION);
    }

    private static String base64OfLength(int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i + 1);
        }
        return Base64.getEncoder().encodeToString(bytes);
    }
}
