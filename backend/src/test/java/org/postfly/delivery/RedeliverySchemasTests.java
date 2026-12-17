package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.postfly.events.EventDeliveries;
import org.postfly.openapi.DeclaredSchemas;
import tools.jackson.databind.JsonNode;

/**
 * Keeps what the OpenAPI document says about the deliveries the same as the code: the states and
 * the origins that there are, and the fields that {@link RedeliveryService} reads.
 */
class RedeliverySchemasTests {

    private final DeclaredSchemas schemas = new DeclaredSchemas(new RedeliverySchemas());

    @Test
    void statesAreTheOnesOfTheCodeAsTheApiWritesThem() {
        assertThat(schemas.wordsOf(EventDeliveries.STATE_SCHEMA))
                .isEqualTo(Arrays.stream(DeliveryState.values()).map(Enum::name).toList())
                .contains("IN_FLIGHT", "FILTERED");
    }

    @Test
    void originsAreTheOnesOfTheCodeAsTheApiWritesThem() {
        assertThat(schemas.wordsOf(EventDeliveries.ORIGIN_SCHEMA))
                .isEqualTo(
                        Arrays.stream(DeliveryOrigin.values())
                                .map(DeliveryOrigin::dbValue)
                                .toList())
                .contains("manual_retry");
    }

    @Test
    void replayHasTheFieldsThatTheServiceReadsAndNeedsNone() {
        assertThat(schemas.fieldsOf(RedeliverySchemas.REPLAY))
                .isEqualTo(RedeliveryService.FIELDS_OF_A_REPLAY);
        assertThat(schemas.requiredOf(RedeliverySchemas.REPLAY)).isEmpty();
        assertThat(schemas.takingNull(RedeliverySchemas.REPLAY)).containsExactly("connectionIds");
        assertThat(schemas.takesNoOtherFields(RedeliverySchemas.REPLAY)).isTrue();
    }

    @Test
    void connectionsOfAReplayAreNamedByTheirIds() {
        assertThat(
                        schemas.written(RedeliverySchemas.REPLAY)
                                .get("properties")
                                .get("connectionIds")
                                .toString())
                .isEqualTo(
                        "{\"type\":[\"array\",\"null\"],"
                                + "\"items\":{\"type\":\"string\",\"format\":\"uuid\"}}");
    }

    @Test
    void bulkRetryHasTheFieldsThatTheServiceReadsAndNeedsItsDestination() {
        assertThat(schemas.fieldsOf(RedeliverySchemas.BULK_RETRY))
                .isEqualTo(RedeliveryService.FIELDS_OF_A_BULK_RETRY);
        assertThat(schemas.requiredOf(RedeliverySchemas.BULK_RETRY))
                .containsExactly("destinationId");
        assertThat(schemas.takingNull(RedeliverySchemas.BULK_RETRY)).containsExactly("from", "to");
        assertThat(schemas.takesNoOtherFields(RedeliverySchemas.BULK_RETRY)).isTrue();
    }

    @Test
    void bulkRetryNamesItsDestinationByAnIdAndItsMomentsAsTimes() {
        JsonNode fields = schemas.written(RedeliverySchemas.BULK_RETRY).get("properties");
        String time = "{\"type\":[\"string\",\"null\"],\"format\":\"date-time\"}";

        assertThat(fields.get("destinationId").toString())
                .isEqualTo("{\"type\":\"string\",\"format\":\"uuid\"}");
        assertThat(fields.get("from").toString()).isEqualTo(time);
        assertThat(fields.get("to").toString()).isEqualTo(time);
    }

    @Test
    void nothingElseIsDeclared() {
        assertThat(schemas.names())
                .containsExactly("BulkRetry", "DeliveryOrigin", "DeliveryState", "Replay");
    }
}
