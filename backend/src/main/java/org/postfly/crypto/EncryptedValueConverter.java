package org.postfly.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores every {@link EncryptedValue} attribute of an entity in a {@code bytea} column. */
@Converter(autoApply = true)
class EncryptedValueConverter implements AttributeConverter<EncryptedValue, byte[]> {

    @Override
    public byte[] convertToDatabaseColumn(EncryptedValue value) {
        return value == null ? null : value.bytes();
    }

    @Override
    public EncryptedValue convertToEntityAttribute(byte[] bytes) {
        return bytes == null ? null : new EncryptedValue(bytes);
    }
}
