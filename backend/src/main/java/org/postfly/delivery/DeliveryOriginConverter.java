package org.postfly.delivery;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores a {@link DeliveryOrigin} as the lower-case value that {@code deliveries.origin} holds. */
@Converter(autoApply = true)
class DeliveryOriginConverter implements AttributeConverter<DeliveryOrigin, String> {

    @Override
    public String convertToDatabaseColumn(DeliveryOrigin origin) {
        return origin == null ? null : origin.dbValue();
    }

    @Override
    public DeliveryOrigin convertToEntityAttribute(String dbValue) {
        return dbValue == null ? null : DeliveryOrigin.fromDbValue(dbValue);
    }
}
