package org.postfly.destinations;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.postfly.common.Header;
import org.postfly.common.InvalidInputException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The headers that a destination adds to every request, as its settings keep them: a JSON object
 * with a text for each header name, which the database has encrypted.
 *
 * <p>The values are tokens and passwords, so no answer of the API has them. An answer has the
 * names. That is why a request changes the headers one by one ({@link #with}): whoever changes one
 * header cannot send the values of the others along, because nothing shows them.
 *
 * <p>What can be the name or the value of a header that is sent is for the {@link
 * DestinationSender} to say. Here are the rules for what someone enters.
 */
final class DestinationHeaders {

    /** The field of the headers, as the API calls it. */
    static final String FIELD = "headers";

    /** How many headers a destination can have. */
    static final int MAX_COUNT = 50;

    /** The longest value that can be entered, in characters. */
    static final int VALUE_MAX = 4000;

    /** What is stored is not a JSON object with a text for each name. */
    static final class Unreadable extends Exception {

        private Unreadable() {
            super("The stored headers are not a JSON object with a text for each name");
        }
    }

    private final List<Header> headers;

    private DestinationHeaders(List<Header> headers) {
        this.headers = List.copyOf(headers);
    }

    /** The headers of a destination that has none. */
    static DestinationHeaders none() {
        return new DestinationHeaders(List.of());
    }

    /**
     * @param json the decrypted value of a destination's headers
     * @throws Unreadable if that is not a JSON object with a text for each name
     */
    static DestinationHeaders read(byte[] json) throws Unreadable {
        JsonNode object;
        try {
            object = JsonMapper.shared().readTree(json);
        } catch (JacksonException e) {
            throw new Unreadable();
        }
        if (object == null || !object.isObject()) {
            throw new Unreadable();
        }
        List<Header> headers = new ArrayList<>();
        for (Map.Entry<String, JsonNode> field : object.properties()) {
            if (!field.getValue().isString()) {
                throw new Unreadable();
            }
            headers.add(new Header(field.getKey(), field.getValue().stringValue()));
        }
        return new DestinationHeaders(headers);
    }

    /**
     * These headers after a change. The change is a JSON object that names the headers it is about:
     *
     * <ul>
     *   <li>A name with a text sets that header. If there is one with this name, in whatever case,
     *       it is replaced where it stands. Otherwise the header is added at the end.
     *   <li>A name with {@code null} takes that header away, if it is there.
     *   <li>The headers that the change does not name stay as they are.
     * </ul>
     *
     * @throws InvalidInputException if the change cannot be used. The message can name a header,
     *     and never has the value of one.
     */
    DestinationHeaders with(JsonNode change) {
        List<Header> changed = new ArrayList<>(headers);
        Set<String> named = new HashSet<>();
        for (Map.Entry<String, JsonNode> field : change.properties()) {
            String name = field.getKey();
            if (!Header.isName(name)) {
                throw invalid(
                        "One of the headers has a name that cannot be the name of an HTTP header."
                                + " A name has up to %d characters: letters, digits, hyphens and"
                                + " a few other signs, without spaces.",
                        Header.NAME_MAX);
            }
            if (!named.add(name.toLowerCase(Locale.ROOT))) {
                throw invalid("The request names the header %s more than once.", name);
            }
            int place = placeOf(changed, name);
            changed.removeIf(header -> header.name().equalsIgnoreCase(name));
            JsonNode value = field.getValue();
            if (value.isNull()) {
                continue;
            }
            if (!value.isString()) {
                throw invalid(
                        "The value of the header %s must be text, or null to take the header away.",
                        name);
            }
            String text = value.stringValue();
            if (text.isBlank()) {
                throw invalid(
                        "The header %s has no value. To take a header away, send null for it.",
                        name);
            }
            if (text.codePointCount(0, text.length()) > VALUE_MAX) {
                throw invalid(
                        "The value of the header %s can have up to %d characters.",
                        name, VALUE_MAX);
            }
            changed.add(place < 0 ? changed.size() : place, new Header(name, text));
        }
        if (changed.size() > MAX_COUNT) {
            throw invalid("A destination can have up to %d headers.", MAX_COUNT);
        }
        return new DestinationHeaders(changed);
    }

    /** Where the first header with this name stands, in whatever case, or -1. */
    private static int placeOf(List<Header> headers, String name) {
        for (int i = 0; i < headers.size(); i++) {
            if (headers.get(i).name().equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    private static InvalidInputException invalid(String message, Object... values) {
        return new InvalidInputException(FIELD, message.formatted(values));
    }

    boolean isEmpty() {
        return headers.isEmpty();
    }

    /** The names of the headers, in their order and as they were entered. */
    List<String> names() {
        return headers.stream().map(Header::name).toList();
    }

    /** The headers as they are kept: a JSON object with a text for each name, in their order. */
    byte[] toJson() {
        ObjectNode object = JsonMapper.shared().createObjectNode();
        for (Header header : headers) {
            object.put(header.name(), header.value());
        }
        return JsonMapper.shared().writeValueAsBytes(object);
    }

    /** The names only. The values are secrets. */
    @Override
    public String toString() {
        return "DestinationHeaders" + names();
    }
}
