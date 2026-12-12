package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Turning the start of an answer's body into text. Reading it is in {@link DeliverySenderTests}.
 */
class ResponseSnippetTests {

    private static final String REPLACEMENT = "�";

    @Test
    void wholeBodyIsDecoded() {
        byte[] body = "Grüße € 🚀".getBytes(StandardCharsets.UTF_8);

        assertThat(ResponseSnippet.decode(body, body.length, true, StandardCharsets.UTF_8))
                .isEqualTo("Grüße € 🚀");
    }

    @Test
    void onlyTheBytesThatWereReadAreDecoded() {
        byte[] buffer = "answer and what the buffer held before".getBytes(StandardCharsets.UTF_8);

        assertThat(ResponseSnippet.decode(buffer, 6, true, StandardCharsets.UTF_8))
                .isEqualTo("answer");
    }

    @Test
    void characterThatIsCutInTwoAtTheEndIsLeftOut() {
        byte[] euro = "ab€".getBytes(StandardCharsets.UTF_8);

        assertThat(ResponseSnippet.decode(euro, 5, false, StandardCharsets.UTF_8)).isEqualTo("ab€");
        assertThat(ResponseSnippet.decode(euro, 4, false, StandardCharsets.UTF_8)).isEqualTo("ab");
        assertThat(ResponseSnippet.decode(euro, 3, false, StandardCharsets.UTF_8)).isEqualTo("ab");
    }

    @Test
    void bodyThatEndsInTheMiddleOfACharacterShowsThat() {
        byte[] euro = "ab€".getBytes(StandardCharsets.UTF_8);

        assertThat(ResponseSnippet.decode(euro, 4, true, StandardCharsets.UTF_8))
                .isEqualTo("ab" + REPLACEMENT);
    }

    @Test
    void bytesThatAreNoCharacterBecomeTheReplacementCharacter() {
        byte[] body = {'a', (byte) 0xff, 'b', (byte) 0xc3, 'c'};

        assertThat(ResponseSnippet.decode(body, body.length, true, StandardCharsets.UTF_8))
                .isEqualTo("a" + REPLACEMENT + "b" + REPLACEMENT + "c");
    }

    @Test
    void bodyIsDecodedInTheCharsetGiven() {
        byte[] latin = {'c', 'a', 'f', (byte) 0xe9};

        assertThat(ResponseSnippet.decode(latin, 4, true, StandardCharsets.ISO_8859_1))
                .isEqualTo("café");
        assertThat(ResponseSnippet.decode(latin, 4, true, StandardCharsets.UTF_8))
                .isEqualTo("caf" + REPLACEMENT);
    }

    @Test
    void charsetWithTwoBytesForACharacterIsDecoded() {
        byte[] body = "héllo".getBytes(StandardCharsets.UTF_16BE);

        assertThat(ResponseSnippet.decode(body, body.length, true, StandardCharsets.UTF_16BE))
                .isEqualTo("héllo");
        assertThat(ResponseSnippet.decode(body, 5, false, StandardCharsets.UTF_16BE))
                .isEqualTo("hé");
    }
}
