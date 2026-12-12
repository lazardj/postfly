package org.postfly.common;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stores a JSON value in a {@code jsonb} column. A JSON {@code null} is stored as SQL {@code NULL}.
 *
 * <p>An attribute that uses it also needs {@code @JdbcTypeCode(SqlTypes.JSON)}, which tells
 * Hibernate that the text goes into a JSON column.
 */
@Converter
public class JsonNodeConverter implements AttributeConverter<JsonNode, String> {

    @Override
    public String convertToDatabaseColumn(JsonNode node) {
        return node == null || node.isNull() ? null : node.toString();
    }

    @Override
    public JsonNode convertToEntityAttribute(String json) {
        return json == null ? null : JsonMapper.shared().readTree(json);
    }
}
