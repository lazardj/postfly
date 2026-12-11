package org.postfly.destinations;

import java.time.Instant;
import java.util.UUID;
import org.postfly.crypto.EncryptedValue;

/**
 * A URL that Postfly delivers events to.
 *
 * @param headers the encrypted JSON object of headers to add to every request, or {@code null}
 * @param signingSecret the encrypted secret Postfly signs outbound requests with, or {@code null}
 *     to send them unsigned
 * @param timeoutMs how long one delivery attempt may take
 * @param maxConcurrency how many deliveries may be in flight to this destination at once
 * @param paused whether deliveries to this destination are held back
 */
public record Destination(
        UUID id,
        String name,
        String url,
        EncryptedValue headers,
        EncryptedValue signingSecret,
        int timeoutMs,
        int maxConcurrency,
        boolean paused,
        Instant createdAt,
        Instant updatedAt) {}
