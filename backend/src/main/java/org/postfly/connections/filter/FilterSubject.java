package org.postfly.connections.filter;

import java.util.List;
import java.util.Optional;
import org.postfly.common.Header;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The webhook that filter rules are checked against: its headers and its body.
 *
 * <p>The body is read as JSON only when a rule asks for it, and only once, however many rules and
 * connections look at it. One instance belongs to one request and is not safe to share between
 * threads.
 */
public final class FilterSubject {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final List<Header> headers;
    private final byte[] body;
    private boolean bodyRead;
    private JsonNode json;

    /**
     * @param body the exact bytes of the request body. They are not changed.
     */
    public FilterSubject(List<Header> headers, byte[] body) {
        this.headers = headers;
        this.body = body;
    }

    /** The first value of the header, looked up without regard to case. */
    Optional<String> header(String name) {
        return headers.stream()
                .filter(header -> header.name().equalsIgnoreCase(name))
                .map(Header::value)
                .findFirst();
    }

    /** The body as JSON, or empty if the body is not valid JSON. */
    Optional<JsonNode> json() {
        if (!bodyRead) {
            bodyRead = true;
            json = read(body);
        }
        return Optional.ofNullable(json);
    }

    private static JsonNode read(byte[] body) {
        try {
            JsonNode node = JSON.readTree(body);
            return node == null || node.isMissingNode() ? null : node;
        } catch (JacksonException e) {
            return null;
        }
    }
}
