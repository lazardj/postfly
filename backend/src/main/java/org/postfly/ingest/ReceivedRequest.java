package org.postfly.ingest;

import java.util.List;
import org.postfly.common.Header;

/**
 * A request to an inbound URL, captured exactly as it arrived.
 *
 * <p>{@link #toString()} shows neither the headers, the query string nor the body.
 *
 * @param path the request path as sent, not decoded
 * @param query the raw query string without the question mark, or {@code null}
 * @param headers every request header, in the order and case it was sent
 * @param body the exact bytes of the request body. Treat the array as read-only.
 * @param contentType the Content-Type header, or {@code null}
 */
public record ReceivedRequest(
        String method,
        String path,
        String query,
        List<Header> headers,
        byte[] body,
        String contentType) {

    @Override
    public String toString() {
        return "ReceivedRequest[method=%s, path=%s, bodyBytes=%d]"
                .formatted(method, path, body.length);
    }
}
