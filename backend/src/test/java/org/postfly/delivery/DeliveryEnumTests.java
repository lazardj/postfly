package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DeliveryEnumTests {

    @Test
    void statesUseTheNamesFromTheSchema() {
        assertThat(DeliveryState.values())
                .extracting(DeliveryState::name)
                .containsExactly(
                        "PENDING", "IN_FLIGHT", "RETRYING", "SUCCEEDED", "FAILED", "FILTERED");
    }

    @Test
    void originsUseTheValuesFromTheSchema() {
        assertThat(DeliveryOrigin.values())
                .extracting(DeliveryOrigin::dbValue)
                .containsExactly("ingest", "replay", "manual_retry");
    }

    @ParameterizedTest
    @EnumSource(DeliveryOrigin.class)
    void everyOriginIsFoundByItsDatabaseValue(DeliveryOrigin origin) {
        assertThat(DeliveryOrigin.fromDbValue(origin.dbValue())).isEqualTo(origin);
    }

    @ParameterizedTest
    @EnumSource(DeliveryOrigin.class)
    void converterStoresAnOriginAsItsDatabaseValueAndReadsItBack(DeliveryOrigin origin) {
        DeliveryOriginConverter converter = new DeliveryOriginConverter();

        assertThat(converter.convertToDatabaseColumn(origin)).isEqualTo(origin.dbValue());
        assertThat(converter.convertToEntityAttribute(origin.dbValue())).isEqualTo(origin);
    }

    @Test
    void converterLeavesAMissingOriginMissing() {
        DeliveryOriginConverter converter = new DeliveryOriginConverter();

        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }

    @Test
    void rejectsAnUnknownOrigin() {
        assertThatThrownBy(() -> DeliveryOrigin.fromDbValue("magic"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown delivery origin: magic");
    }
}
