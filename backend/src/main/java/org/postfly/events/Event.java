package org.postfly.events;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.postfly.common.Header;

/**
 * One request that a source received, exactly as it arrived. An event never changes.
 *
 * <p>{@link #toString()} shows neither the headers, the query string nor the body, so an event can
 * be logged safely.
 *
 * @param dedupeKey the key that identifies a repeated webhook, or {@code null} if the source does
 *     not deduplicate
 * @param query the raw query string without the question mark, or {@code null}
 * @param headers every request header, in the order and case it was sent
 * @param body the exact bytes of the request body. Treat the array as read-only.
 * @param verified whether the source's verifier accepted the signature
 */
public record Event(
        UUID id,
        UUID sourceId,
        String dedupeKey,
        String method,
        String path,
        String query,
        List<Header> headers,
        byte[] body,
        String contentType,
        boolean verified,
        Instant receivedAt) {

    /** Compares the body by content, which a record does not do for an array on its own. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Event that
                && verified == that.verified
                && Objects.equals(id, that.id)
                && Objects.equals(sourceId, that.sourceId)
                && Objects.equals(dedupeKey, that.dedupeKey)
                && Objects.equals(method, that.method)
                && Objects.equals(path, that.path)
                && Objects.equals(query, that.query)
                && Objects.equals(headers, that.headers)
                && Arrays.equals(body, that.body)
                && Objects.equals(contentType, that.contentType)
                && Objects.equals(receivedAt, that.receivedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                id,
                sourceId,
                dedupeKey,
                method,
                path,
                query,
                headers,
                Arrays.hashCode(body),
                contentType,
                verified,
                receivedAt);
    }

    @Override
    public String toString() {
        return "Event[id=%s, sourceId=%s, method=%s, path=%s, bodyBytes=%d]"
                .formatted(id, sourceId, method, path, body.length);
    }
}
