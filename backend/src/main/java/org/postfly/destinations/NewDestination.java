package org.postfly.destinations;

import org.postfly.crypto.EncryptedValue;

/** The values for a destination that does not exist yet. See {@link Destination} for the fields. */
public record NewDestination(
        String name,
        String url,
        EncryptedValue headers,
        EncryptedValue signingSecret,
        int timeoutMs,
        int maxConcurrency,
        boolean paused) {}
