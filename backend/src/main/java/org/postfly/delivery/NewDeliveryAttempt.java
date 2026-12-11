package org.postfly.delivery;

import java.util.List;
import java.util.UUID;
import org.postfly.common.Header;

/** An attempt that is not stored yet. See {@link DeliveryAttempt} for the fields. */
public record NewDeliveryAttempt(
        UUID deliveryId,
        int attemptNumber,
        Integer statusCode,
        Integer durationMs,
        List<Header> responseHeaders,
        String responseSnippet,
        String error) {}
