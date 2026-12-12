package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

class JsonNodeConverterTests {

    private final JsonNodeConverter converter = new JsonNodeConverter();

    @Test
    void jsonIsStoredAsItsText() {
        JsonNode node = JsonMapper.shared().readTree("{\"a\": [1, \"two\", null], \"b\": {}}");

        assertThat(converter.convertToDatabaseColumn(node))
                .isEqualTo("{\"a\":[1,\"two\",null],\"b\":{}}");
    }

    @Test
    void storedTextIsReadAsJson() {
        assertThat(converter.convertToEntityAttribute("{\"a\": [1, \"two\", null], \"b\": {}}"))
                .isEqualTo(JsonMapper.shared().readTree("{\"a\":[1,\"two\",null],\"b\":{}}"));
        assertThat(converter.convertToEntityAttribute("[]").isArray()).isTrue();
    }

    @Test
    void nothingAndJsonNullAreBothStoredAsSqlNull() {
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToDatabaseColumn(JsonNodeFactory.instance.nullNode())).isNull();
    }

    @Test
    void sqlNullIsReadAsNothing() {
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }

    @Test
    void emptyTextAndFalseAreValuesAndNotNull() {
        assertThat(converter.convertToDatabaseColumn(JsonNodeFactory.instance.stringNode("")))
                .isEqualTo("\"\"");
        assertThat(converter.convertToDatabaseColumn(JsonNodeFactory.instance.booleanNode(false)))
                .isEqualTo("false");
    }
}
