package org.postfly.sources;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores a {@link DedupeMode} as the lower-case value that {@code sources.dedupe_mode} holds. */
@Converter(autoApply = true)
class DedupeModeConverter implements AttributeConverter<DedupeMode, String> {

    @Override
    public String convertToDatabaseColumn(DedupeMode mode) {
        return mode == null ? null : mode.dbValue();
    }

    @Override
    public DedupeMode convertToEntityAttribute(String dbValue) {
        return dbValue == null ? null : DedupeMode.fromDbValue(dbValue);
    }
}
