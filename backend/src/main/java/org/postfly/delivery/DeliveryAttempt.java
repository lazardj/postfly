package org.postfly.delivery;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.postfly.common.Header;

/**
 * One HTTP try of a delivery.
 *
 * @param attemptNumber 1 for the first try of the delivery, 2 for the second, and so on
 * @param statusCode the HTTP status of the response, or {@code null} if there was none
 * @param durationMs how long the try took, or {@code null} if no request was sent
 * @param responseHeaders the response headers, or {@code null} if there was no response
 * @param responseSnippet the start of the response body, or {@code null}
 * @param error what went wrong when it was not a plain HTTP status: a timeout, a refused
 *     connection, a blocked address. Otherwise {@code null}.
 */
public record DeliveryAttempt(
        UUID id,
        UUID deliveryId,
        int attemptNumber,
        Instant attemptedAt,
        Integer statusCode,
        Integer durationMs,
        List<Header> responseHeaders,
        String responseSnippet,
        String error) {}
