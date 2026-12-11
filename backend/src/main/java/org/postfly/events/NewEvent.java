package org.postfly.events;

import java.util.List;
import java.util.UUID;
import org.postfly.common.Header;

/**
 * A request that was received and is not stored yet. See {@link Event} for the fields.
 *
 * <p>{@link #toString()} shows neither the headers, the query string nor the body.
 */
public record NewEvent(
        UUID sourceId,
        String dedupeKey,
        String method,
        String path,
        String query,
        List<Header> headers,
        byte[] body,
        String contentType,
        boolean verified) {

    @Override
    public String toString() {
        return "NewEvent[sourceId=%s, method=%s, path=%s, bodyBytes=%d]"
                .formatted(sourceId, method, path, body.length);
    }
}
