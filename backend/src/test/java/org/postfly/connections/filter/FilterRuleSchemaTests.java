package org.postfly.connections.filter;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.core.util.Json31;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps what the OpenAPI document says about a filter rule the same as what {@link FilterRule}
 * reads.
 */
class FilterRuleSchemaTests {

    private final JsonNode schema =
            JsonMapper.shared()
                    .readTree(Json31.mapper().writeValueAsString(FilterRules.ruleSchema()));

    @Test
    void ruleHasTheFieldsThatAreReadAndNoOthers() {
        assertThat(new TreeSet<>(schema.get("properties").propertyNames()))
                .isEqualTo(new TreeSet<>(FilterRule.FIELDS));
        assertThat(schema.get("additionalProperties").booleanValue()).isFalse();
    }

    @Test
    void ruleNeedsItsOperatorAndNothingElseInEveryCase() {
        // It needs path or header as well, one of the two, which a list of fields cannot say.
        assertThat(schema.get("required").toString()).isEqualTo("[\"op\"]");
    }

    @Test
    void operatorsAreTheOnesOfTheCodeAsARuleWritesThem() {
        List<String> operators = new ArrayList<>();
        schema.get("properties")
                .get("op")
                .get("enum")
                .forEach(op -> operators.add(op.stringValue()));

        assertThat(operators)
                .isEqualTo(Arrays.stream(Operator.values()).map(Operator::jsonName).toList())
                .contains("eq", "gte", "exists");
    }

    @Test
    void pathAndHeaderAreTextAndTheValueIsAnything() {
        JsonNode fields = schema.get("properties");

        assertThat(fields.get("path").toString()).isEqualTo("{\"type\":\"string\"}");
        assertThat(fields.get("header").toString()).isEqualTo("{\"type\":\"string\"}");
        assertThat(fields.get("value").toString()).isEqualTo("{}");
    }
}
