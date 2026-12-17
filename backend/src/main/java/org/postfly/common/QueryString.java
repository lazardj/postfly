package org.postfly.common;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the query string of a URL into its parameters: {@code source=...&limit=5}.
 *
 * <p>A name and a value are read as a form writes them: a {@code +} is a space, and a {@code %}
 * with two hex digits is one byte of a text in UTF-8. A query string that is not written so is
 * refused as a whole and not read as far as it goes. A parameter that was skipped would leave an
 * answer that looks as if it had been asked for.
 */
final class QueryString {

    static final String UNREADABLE_MESSAGE =
            "The query string of the request cannot be read. Write its names and values as"
                    + " UTF-8, with a % and two hex digits for a byte that a URL cannot have.";

    private QueryString() {}

    /**
     * @param query the query string as it was sent, still encoded, or {@code null} if the URL has
     *     none
     * @return the values of every parameter, the parameters in the order in which the query string
     *     has them first. A name without a value has an empty one.
     * @throws InvalidInputException if the query string cannot be read
     */
    static Map<String, List<String>> parse(String query) {
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        if (query == null) {
            return parameters;
        }
        int start = 0;
        while (start < query.length()) {
            int end = query.indexOf('&', start);
            if (end < 0) {
                end = query.length();
            }
            // Nothing between two signs is no parameter: "a=1&&b=2" has two.
            if (end > start) {
                int equals = query.indexOf('=', start);
                boolean hasValue = equals >= 0 && equals < end;
                String name = decoded(query, start, hasValue ? equals : end);
                if (name.isEmpty()) {
                    // A value that belongs to no name: "=5".
                    throw unreadable();
                }
                String value = hasValue ? decoded(query, equals + 1, end) : "";
                parameters.computeIfAbsent(name, first -> new ArrayList<>()).add(value);
            }
            start = end + 1;
        }
        return parameters;
    }

    private static String decoded(String query, int from, int to) {
        // Every character gives one byte at most.
        byte[] bytes = new byte[to - from];
        int length = 0;
        for (int at = from; at < to; at++) {
            char character = query.charAt(at);
            if (character == '+') {
                bytes[length++] = ' ';
            } else if (character == '%') {
                if (at + 2 >= to) {
                    throw unreadable();
                }
                int high = hexDigit(query.charAt(at + 1));
                int low = hexDigit(query.charAt(at + 2));
                if (high < 0 || low < 0) {
                    throw unreadable();
                }
                bytes[length++] = (byte) (high << 4 | low);
                at += 2;
            } else if (character > 0x7F) {
                // A URL is ASCII. A server lets no other character get this far.
                throw unreadable();
            } else {
                bytes[length++] = (byte) character;
            }
        }
        try {
            // Not the lenient way of new String(bytes, UTF_8), which puts a replacement where
            // the bytes are no UTF-8: the request would then ask for something that it never
            // named.
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, length))
                    .toString();
        } catch (CharacterCodingException e) {
            throw unreadable();
        }
    }

    /** The digits of ASCII only: {@link Character#digit} takes those of other scripts too. */
    private static int hexDigit(char character) {
        if (character >= '0' && character <= '9') {
            return character - '0';
        }
        if (character >= 'a' && character <= 'f') {
            return character - 'a' + 10;
        }
        if (character >= 'A' && character <= 'F') {
            return character - 'A' + 10;
        }
        return -1;
    }

    /** Without the query string: it can have what someone searches for. */
    private static InvalidInputException unreadable() {
        return new InvalidInputException(null, UNREADABLE_MESSAGE);
    }
}
