package org.postfly.delivery;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.postfly.common.Header;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The headers of the request that carries an event to a destination. They come from three places,
 * and a later one replaces an earlier one of the same name:
 *
 * <ol>
 *   <li>the headers of the event, as the source sent them, without those that belong to one
 *       connection or to whoever sends
 *   <li>the headers that the destination's settings add
 *   <li>the headers that Postfly adds
 * </ol>
 *
 * <p>A header value has one character for each byte that goes over the wire, which is how an event
 * stores the headers it received.
 */
final class OutboundHeaders {

    static final String EVENT_ID = "Postfly-Event-Id";
    static final String DELIVERY_ID = "Postfly-Delivery-Id";
    static final String ATTEMPT = "Postfly-Attempt";
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String SIGNATURE = "Postfly-Signature";

    /** On a test request, which carries no event. Its value is {@link #TEST_VALUE}. */
    static final String TEST = "Postfly-Test";

    static final String TEST_VALUE = "true";

    /**
     * Postfly's own headers. What a source or a destination's settings say under these names never
     * reaches the destination, so that it can rely on them.
     */
    static final Set<String> OF_POSTFLY =
            Set.of(
                    "postfly-event-id",
                    "postfly-delivery-id",
                    "postfly-attempt",
                    "idempotency-key",
                    "postfly-signature",
                    "postfly-test");

    /** These describe one connection and not the message (RFC 9110, section 7.6.1). */
    static final Set<String> OF_THE_CONNECTION =
            Set.of(
                    "connection",
                    "keep-alive",
                    "proxy-authenticate",
                    "proxy-authorization",
                    "proxy-connection",
                    "te",
                    "trailer",
                    "transfer-encoding",
                    "upgrade");

    /**
     * These are for whoever sends the request to decide. Postfly reads the answer itself, so it
     * does not pass on which encodings the source would have accepted.
     */
    static final Set<String> OF_THE_SENDER =
            Set.of("host", "content-length", "expect", "accept-encoding");

    /** Cookies belong to the source and Postfly, and not to the destination. */
    static final String COOKIE = "cookie";

    private static final String NOT_IN_A_NAME = "\"(),/:;<=>?@[\\]{}";

    private OutboundHeaders() {}

    /**
     * @param received the headers of the event
     * @param ofDestination the headers that the destination's settings add, as {@link
     *     #ofDestination} read them
     * @param ofPostfly the headers that Postfly adds
     * @return the headers of the request, in the order to send them
     */
    static List<Header> build(
            List<Header> received, List<Header> ofDestination, List<Header> ofPostfly) {
        Set<String> leftOut = new HashSet<>(OF_POSTFLY);
        leftOut.addAll(OF_THE_CONNECTION);
        leftOut.addAll(OF_THE_SENDER);
        leftOut.add(COOKIE);
        for (Header header : received) {
            if (header.name().equalsIgnoreCase("Connection")) {
                // A sender lists there what else is meant for its connection only.
                for (String name : header.value().split(",")) {
                    leftOut.add(lowerCase(name.strip()));
                }
            }
        }
        List<Header> headers = new ArrayList<>();
        for (Header header : received) {
            if (!leftOut.contains(lowerCase(header.name()))) {
                headers.add(header);
            }
        }
        replace(headers, ofDestination);
        replace(headers, ofPostfly);
        return headers;
    }

    private static void replace(List<Header> headers, List<Header> later) {
        Set<String> names = new HashSet<>();
        for (Header header : later) {
            names.add(lowerCase(header.name()));
        }
        headers.removeIf(header -> names.contains(lowerCase(header.name())));
        headers.addAll(later);
    }

    /**
     * Reads the headers that a destination's settings add.
     *
     * @param json the decrypted value of the destination's headers: a JSON object with a text for
     *     each header name, such as {@code {"Authorization": "Bearer ..."}}
     * @return the headers in the order of the object. A value that is not ASCII goes over the wire
     *     as UTF-8.
     * @throws UnusableDestinationException if that is not what the value is, or if a header cannot
     *     be sent
     */
    static List<Header> ofDestination(byte[] json) throws UnusableDestinationException {
        JsonNode object;
        try {
            object = JsonMapper.shared().readTree(json);
        } catch (JacksonException e) {
            throw new UnusableDestinationException("The destination's headers cannot be read.");
        }
        if (object == null || !object.isObject()) {
            throw new UnusableDestinationException("The destination's headers cannot be read.");
        }
        List<Header> headers = new ArrayList<>();
        for (Map.Entry<String, JsonNode> field : object.properties()) {
            String name = field.getKey();
            if (!isName(name)) {
                throw new UnusableDestinationException(
                        "One of the destination's headers has a name that is not valid.");
            }
            String lowerCase = lowerCase(name);
            if (OF_POSTFLY.contains(lowerCase)
                    || OF_THE_CONNECTION.contains(lowerCase)
                    || OF_THE_SENDER.contains(lowerCase)) {
                throw new UnusableDestinationException(
                        "The destination's header "
                                + name
                                + " cannot be set. Postfly decides it for every request.");
            }
            if (!field.getValue().isString()) {
                throw new UnusableDestinationException(
                        "The destination's header " + name + " has a value that is not text.");
            }
            String value = field.getValue().asString();
            if (hasControlCharacter(value)) {
                throw new UnusableDestinationException(
                        "The destination's header "
                                + name
                                + " has a line break or another control character in its value.");
            }
            headers.add(new Header(name, oneCharacterForEachByte(value)));
        }
        return headers;
    }

    /** Whether the text can be the name of a header: a token, as RFC 9110 calls it. */
    private static boolean isName(String text) {
        if (text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= ' ' || c >= 0x7F || NOT_IN_A_NAME.indexOf(c) >= 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < ' ' && c != '\t') || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String oneCharacterForEachByte(String value) {
        return new String(value.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    private static String lowerCase(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
