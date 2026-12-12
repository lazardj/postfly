package org.postfly.delivery;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;

/** The start of an answer's body, as text for the people who look at a delivery. */
final class ResponseSnippet {

    /** How much of a body is read: 2 KB. What comes after is of no use to Postfly. */
    static final int BYTES = 2048;

    private ResponseSnippet() {}

    /**
     * Reads the start of the body. A body that breaks off or stops coming is kept as far as it
     * came, because the answer's status has arrived by then, and that is what counts.
     *
     * <p>The stream of the body is left open. Closing it would read the body to its end, however
     * long that is. Whoever asked for the answer ends the connection instead.
     *
     * @param body the body of the answer, or {@code null} if it has none
     * @return the text, or {@code null} if there is none
     */
    static String read(HttpEntity body) {
        if (body == null) {
            return null;
        }
        byte[] start = new byte[BYTES];
        int length = 0;
        boolean whole = false;
        try {
            InputStream stream = body.getContent();
            while (length < BYTES) {
                int read = stream.read(start, length, BYTES - length);
                if (read < 0) {
                    whole = true;
                    break;
                }
                length += read;
            }
        } catch (IOException e) {
            // What has arrived is kept.
        }
        return length == 0 ? null : decode(start, length, whole, charset(body));
    }

    /**
     * @param whole whether these bytes are all of the body. If they are not, a character that is
     *     cut in two at the end is left out. Bytes that are no character at all become U+FFFD.
     */
    static String decode(byte[] bytes, int length, boolean whole, Charset charset) {
        CharsetDecoder decoder =
                charset.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE);
        CharBuffer text = CharBuffer.allocate((int) Math.ceil(length * decoder.maxCharsPerByte()));
        decoder.decode(ByteBuffer.wrap(bytes, 0, length), text, whole);
        if (whole) {
            decoder.flush(text);
        }
        return text.flip().toString();
    }

    /** The charset that the answer names in its {@code Content-Type}, otherwise UTF-8. */
    private static Charset charset(HttpEntity body) {
        ContentType type = ContentType.parseLenient(body.getContentType());
        Charset named = type == null ? null : type.getCharset();
        return named != null ? named : StandardCharsets.UTF_8;
    }
}
