package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HmacTests {

    private static final byte[] KEY = "Jefe".getBytes(StandardCharsets.UTF_8);

    /** RFC 4231, test case 2. */
    @Test
    void computesTheRfcTestVector() {
        byte[] message = "what do ya want for nothing?".getBytes(StandardCharsets.UTF_8);

        assertThat(HexFormat.of().formatHex(Hmac.compute(Hmac.Algorithm.SHA256, KEY, message)))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void joinsThePartsInOrder() {
        byte[] whole = "1700000000.{\"id\": 1}".getBytes(StandardCharsets.UTF_8);
        byte[] timestamp = "1700000000".getBytes(StandardCharsets.UTF_8);
        byte[] dot = ".".getBytes(StandardCharsets.UTF_8);
        byte[] body = "{\"id\": 1}".getBytes(StandardCharsets.UTF_8);

        assertThat(Hmac.compute(Hmac.Algorithm.SHA256, KEY, timestamp, dot, body))
                .isEqualTo(Hmac.compute(Hmac.Algorithm.SHA256, KEY, whole));
    }

    @Test
    void parsesHexInEitherCase() {
        assertThat(Hmac.parseHex("00ff7a")).contains(new byte[] {0, (byte) 0xff, 0x7a});
        assertThat(Hmac.parseHex("00FF7A")).contains(new byte[] {0, (byte) 0xff, 0x7a});
        assertThat(Hmac.parseHex("")).contains(new byte[0]);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "00f", "zz", "00 ff", "0x00", "sha256=00"})
    void textThatIsNotHexHasNoBytes(String text) {
        assertThat(Hmac.parseHex(text)).isEmpty();
    }

    @Test
    void parsesBase64() {
        assertThat(Hmac.parseBase64("AP96")).contains(new byte[] {0, (byte) 0xff, 0x7a});
        assertThat(Hmac.parseBase64("AP8=")).contains(new byte[] {0, (byte) 0xff});
        assertThat(Hmac.parseBase64("")).contains(new byte[0]);
    }

    @ParameterizedTest
    @ValueSource(strings = {"A", "AP8=x", "AP 96", "AP-_", "sha256=AP96", "AP96\n"})
    void textThatIsNotBase64HasNoBytes(String text) {
        assertThat(Hmac.parseBase64(text)).isEmpty();
    }

    @Test
    void matchesOnlyEqualSignatures() {
        assertThat(Hmac.matches(new byte[] {1, 2, 3}, new byte[] {1, 2, 3})).isTrue();
        assertThat(Hmac.matches(new byte[] {1, 2, 3}, new byte[] {1, 2, 4})).isFalse();
        assertThat(Hmac.matches(new byte[] {1, 2, 3}, new byte[] {1, 2})).isFalse();
        assertThat(Hmac.matches(new byte[] {1, 2, 3}, new byte[0])).isFalse();
    }
}
