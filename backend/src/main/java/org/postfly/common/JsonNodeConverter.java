package org.postfly.common;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.hibernate.annotations.Immutable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stores a JSON value in a {@code jsonb} column. A JSON {@code null} is stored as SQL {@code NULL}.
 *
 * <p>An attribute that uses it also needs {@code @JdbcTypeCode(SqlTypes.JSON)}, which tells
 * Hibernate that the text goes into a JSON column.
 *
 * <p>A JSON value is changed by putting another one in its place, never by editing it: Hibernate
 * would not notice the edit and would not save it. In return it does not have to keep a second copy
 * of every JSON value it reads, which matters where many rows are read for every webhook.
 */
@Converter
@Immutable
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
