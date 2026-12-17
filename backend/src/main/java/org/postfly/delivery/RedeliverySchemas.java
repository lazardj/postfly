package org.postfly.delivery;

import static org.postfly.openapi.ApiSchema.fields;
import static org.postfly.openapi.ApiSchema.id;
import static org.postfly.openapi.ApiSchema.listOf;
import static org.postfly.openapi.ApiSchema.oneOf;
import static org.postfly.openapi.ApiSchema.orNull;
import static org.postfly.openapi.ApiSchema.time;

import io.swagger.v3.oas.models.media.Schema;
import java.util.Arrays;
import java.util.Map;
import org.postfly.events.EventDeliveries;
import org.postfly.openapi.ApiSchemas;
import org.springframework.stereotype.Component;

/**
 * What the OpenAPI document says about the deliveries that no class stands for: the states and the
 * origins that a delivery can have, and the fields of the requests that send again, which {@link
 * RedeliveryService} reads one by one.
 */
@Component
class RedeliverySchemas implements ApiSchemas {

    /** What a replay of an event can name. */
    static final String REPLAY = "Replay";

    /** What a retry of the failed deliveries to a destination names. */
    static final String BULK_RETRY = "BulkRetry";

    @Override
    public Map<String, Schema<?>> schemas() {
        return Map.of(
                EventDeliveries.STATE_SCHEMA,
                oneOf(Arrays.stream(DeliveryState.values()).map(Enum::name).toList()),
                EventDeliveries.ORIGIN_SCHEMA,
                oneOf(Arrays.stream(DeliveryOrigin.values()).map(DeliveryOrigin::dbValue).toList()),
                REPLAY,
                // Without the list, or with null, the replay goes through every enabled connection.
                fields().optional(RedeliveryService.CONNECTION_IDS, orNull(listOf(id()))).schema(),
                BULK_RETRY,
                fields().required(RedeliveryService.DESTINATION_ID, id())
                        .optional(RedeliveryService.FROM, orNull(time()))
                        .optional(RedeliveryService.TO, orNull(time()))
                        .schema());
    }
}
