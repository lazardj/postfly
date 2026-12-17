package org.postfly.delivery;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.postfly.common.ApiError;
import org.postfly.common.ApiException;
import org.postfly.common.JsonFields;
import org.postfly.events.EventDeliveries.DeliveryView;
import org.postfly.events.EventService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Sending again: the replay of an event, the retry of a failed delivery, and the retry of all
 * failed deliveries to a destination. A signed-in user and an API key can both do everything here.
 *
 * <p>Each of these stores new deliveries and answers at once. The worker sends them like any other
 * delivery, so an answer says what was put in the queue and not what a destination made of it.
 */
@RestController
@RequestMapping("/api")
class RedeliveryController {

    static final String NO_SUCH_DELIVERY_MESSAGE = "There is no delivery with this id.";

    private final RedeliveryService redelivery;

    RedeliveryController(RedeliveryService redelivery) {
        this.redelivery = redelivery;
    }

    /**
     * @param deliveries the new deliveries, in the form that an event shows its deliveries in, in
     *     the order of their connections
     */
    record Replayed(List<DeliveryView> deliveries) {}

    /**
     * @param retried how many failed deliveries were retried
     */
    record BulkRetried(int retried) {}

    /**
     * Replays an event through every enabled connection of its source, or through the connections
     * that {@code connectionIds} names. A request without a body replays through all of them.
     */
    @PostMapping("/events/{id}/replay")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = RedeliverySchemas.REPLAY)))
    Replayed replayEvent(@PathVariable UUID id, @RequestBody(required = false) JsonNode body) {
        JsonFields fields = JsonFields.ofOptional(body, RedeliveryService.FIELDS_OF_A_REPLAY);
        return new Replayed(
                redelivery
                        .replay(id, fields)
                        .orElseThrow(() -> notFound(EventService.NO_SUCH_EVENT_MESSAGE)));
    }

    /** Retries a failed delivery, and answers the new delivery. */
    @PostMapping("/deliveries/{id}/retry")
    DeliveryView retryDelivery(
            @PathVariable UUID id,
            @Parameter(hidden = true) @RequestBody(required = false) JsonNode body) {
        JsonFields.takesNone(body, JsonFields.NO_FIELDS_MESSAGE);
        return redelivery.retry(id).orElseThrow(() -> notFound(NO_SUCH_DELIVERY_MESSAGE));
    }

    /**
     * Retries the failed deliveries to the destination that {@code destinationId} names, all of
     * them or those that failed from the moment {@code from} on and before the moment {@code to}.
     */
    @PostMapping("/deliveries/bulk-retry")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = RedeliverySchemas.BULK_RETRY)))
    BulkRetried retryFailedDeliveries(@RequestBody JsonNode body) {
        return new BulkRetried(
                redelivery.retryFailed(
                        JsonFields.of(body, RedeliveryService.FIELDS_OF_A_BULK_RETRY)));
    }

    private static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ApiError.NOT_FOUND, message);
    }
}
