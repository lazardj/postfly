package org.postfly.crypto;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.hibernate.annotations.Immutable;

/**
 * Stores every {@link EncryptedValue} attribute of an entity in a {@code bytea} column.
 *
 * <p>An encrypted value cannot be edited, which {@code @Immutable} tells Hibernate, so that it does
 * not keep a second copy of every value it reads.
 */
@Converter(autoApply = true)
@Immutable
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
