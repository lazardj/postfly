package org.postfly.events;

import java.time.Instant;
import java.util.UUID;

/**
 * An event without its headers and without its body: what a list of events shows of each one. A
 * body can be large, and a list must not read fifty of them to show none.
 *
 * @param dedupeKey the key that identifies a repeated webhook, or {@code null}
 * @param query the raw query string without the question mark, or {@code null}
 * @param bodySize how many bytes the body has
 * @param verified whether the source's verifier accepted the signature
 */
public record EventSummary(
        UUID id,
        UUID sourceId,
        String dedupeKey,
        String method,
        String path,
        String query,
        String contentType,
        int bodySize,
        boolean verified,
        Instant receivedAt) {

    /** Without the query string, which can carry a token, as {@link Event}. */
    @Override
    public String toString() {
        return "EventSummary[id=%s, sourceId=%s, method=%s, path=%s, bodyBytes=%d]"
                .formatted(id, sourceId, method, path, bodySize);
    }
}
