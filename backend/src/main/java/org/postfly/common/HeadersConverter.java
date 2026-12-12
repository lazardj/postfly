package org.postfly.common;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Stores headers in a {@code jsonb} column, as an array of {@code [name, value]} pairs. An array
 * keeps the order, the case of the names and repeated names; a JSON object would not.
 *
 * <p>An attribute that uses it also needs {@code @JdbcTypeCode(SqlTypes.JSON)}, which tells
 * Hibernate that the text goes into a JSON column.
 */
@Converter
public class HeadersConverter implements AttributeConverter<List<Header>, String> {

    @Override
    public String convertToDatabaseColumn(List<Header> headers) {
        return toJson(headers);
    }

    @Override
    public List<Header> convertToEntityAttribute(String json) {
        return fromJson(json);
    }

    /** The headers as the JSON text that is stored, for statements that are written by hand. */
    public static String toJson(List<Header> headers) {
        if (headers == null) {
            return null;
        }
        ArrayNode pairs = JsonNodeFactory.instance.arrayNode();
        for (Header header : headers) {
            pairs.addArray().add(header.name()).add(header.value());
        }
        return pairs.toString();
    }

    /** The headers that a stored JSON text holds, as a list that cannot be changed. */
    public static List<Header> fromJson(String json) {
        if (json == null) {
            return null;
        }
        JsonNode pairs = JsonMapper.shared().readTree(json);
        List<Header> headers = new ArrayList<>(pairs.size());
        for (JsonNode pair : pairs) {
            headers.add(new Header(pair.get(0).asString(), pair.get(1).asString()));
        }
        return Collections.unmodifiableList(headers);
    }
}
