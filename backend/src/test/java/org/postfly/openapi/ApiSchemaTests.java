package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.postfly.openapi.ApiSchema.anyObject;
import static org.postfly.openapi.ApiSchema.anything;
import static org.postfly.openapi.ApiSchema.fields;
import static org.postfly.openapi.ApiSchema.id;
import static org.postfly.openapi.ApiSchema.listOf;
import static org.postfly.openapi.ApiSchema.mapOf;
import static org.postfly.openapi.ApiSchema.named;
import static org.postfly.openapi.ApiSchema.number;
import static org.postfly.openapi.ApiSchema.oneOf;
import static org.postfly.openapi.ApiSchema.orNull;
import static org.postfly.openapi.ApiSchema.text;
import static org.postfly.openapi.ApiSchema.time;
import static org.postfly.openapi.ApiSchema.truth;
import static org.postfly.openapi.ApiSchema.wholeNumber;

import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The schemas that {@link ApiSchema} builds, as the OpenAPI document has them. */
class ApiSchemaTests {

    @Test
    void plainValuesHaveTheirType() {
        assertThat(written(text())).isEqualTo("{\"type\":\"string\"}");
        assertThat(written(truth())).isEqualTo("{\"type\":\"boolean\"}");
        assertThat(written(anything())).isEqualTo("{}");
    }

    @Test
    void idAndTimeAreTextOfAFormat() {
        assertThat(written(id())).isEqualTo("{\"type\":\"string\",\"format\":\"uuid\"}");
        assertThat(written(time())).isEqualTo("{\"type\":\"string\",\"format\":\"date-time\"}");
    }

    @Test
    void textOutOfAFewWordsNamesTheWordsInTheirOrder() {
        assertThat(written(oneOf(List.of("b", "a", "c"))))
                .isEqualTo("{\"type\":\"string\",\"enum\":[\"b\",\"a\",\"c\"]}");
    }

    @Test
    void numbersHaveTheirSmallestAndTheirLargest() {
        assertThat(
                        same(
                                wholeNumber(100, 60_000),
                                "{\"type\":\"integer\",\"minimum\":100,\"maximum\":60000}"))
                .isTrue();
        assertThat(same(wholeNumber(-1, 0), "{\"type\":\"integer\",\"minimum\":-1,\"maximum\":0}"))
                .isTrue();
        assertThat(same(number(0, 1), "{\"type\":\"number\",\"minimum\":0,\"maximum\":1}"))
                .isTrue();
    }

    @Test
    void objectThatCanHaveAnyFieldsSaysSo() {
        // Without it, a client that is generated from the document takes the object for one that
        // can have no fields at all.
        assertThat(written(anyObject()))
                .isEqualTo("{\"type\":\"object\",\"additionalProperties\":true}");
        assertThat(written(mapOf(text())))
                .isEqualTo("{\"type\":\"object\",\"additionalProperties\":{\"type\":\"string\"}}");
    }

    @Test
    void listNamesWhatItsEntriesAre() {
        assertThat(written(listOf(id())))
                .isEqualTo(
                        "{\"type\":\"array\",\"items\":{\"type\":\"string\",\"format\":\"uuid\"}}");
    }

    @Test
    void namedSchemaIsPointedAt() {
        assertThat(written(named("Thing"))).isEqualTo("{\"$ref\":\"#/components/schemas/Thing\"}");
    }

    @Test
    void valueThatCanBeNullHasNullAsASecondType() {
        assertThat(written(orNull(text()))).isEqualTo("{\"type\":[\"string\",\"null\"]}");
        assertThat(written(orNull(id())))
                .isEqualTo("{\"type\":[\"string\",\"null\"],\"format\":\"uuid\"}");
        assertThat(written(orNull(listOf(text()))))
                .isEqualTo("{\"type\":[\"array\",\"null\"],\"items\":{\"type\":\"string\"}}");
        assertThat(written(orNull(orNull(truth()))))
                .as("null is there once")
                .isEqualTo("{\"type\":[\"boolean\",\"null\"]}");
    }

    @Test
    void namedSchemaThatCanBeNullIsOneOfTheTwo() {
        // A type next to the name would be held against the value as well as the named schema.
        assertThat(written(orNull(named("Thing"))))
                .isEqualTo(
                        "{\"oneOf\":[{\"$ref\":\"#/components/schemas/Thing\"},"
                                + "{\"type\":\"null\"}]}");
    }

    @Test
    void whatTakesAnythingTakesNullAlready() {
        assertThat(written(orNull(anything()))).isEqualTo("{}");
    }

    @Test
    void fieldsAreInTheOrderTheyWereAddedInAndNoOthersAreTaken() {
        Schema<?> schema =
                fields().required("name", text())
                        .optional("slug", orNull(text()))
                        .required("enabled", truth())
                        .schema();

        assertThat(
                        same(
                                schema,
                                """
                                {"type": "object", "additionalProperties": false,
                                 "required": ["enabled", "name"],
                                 "properties": {"name": {"type": "string"},
                                                "slug": {"type": ["string", "null"]},
                                                "enabled": {"type": "boolean"}}}
                                """))
                .isTrue();
        assertThat(JsonMapper.shared().readTree(written(schema)).get("properties").propertyNames())
                .containsExactly("name", "slug", "enabled");
    }

    @Test
    void objectWithoutFieldsTakesNone() {
        assertThat(written(fields().schema()))
                .isEqualTo("{\"type\":\"object\",\"additionalProperties\":false}");
    }

    @Test
    void fieldCannotBeAddedTwice() {
        assertThatThrownBy(() -> fields().optional("name", text()).required("name", text()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The field name is there twice");
        assertThatThrownBy(() -> fields().required("name", text()).optional("name", text()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyCallGivesASchemaOfItsOwn() {
        // A schema is changed where it is made to take null. That must not reach another field.
        Schema<?> first = text();
        orNull(first);

        assertThat(written(text())).isEqualTo("{\"type\":\"string\"}");
        assertThat(written(first)).isEqualTo("{\"type\":[\"string\",\"null\"]}");
    }

    /** The schema as the document has it: written by the mapper that springdoc writes with. */
    private static String written(Schema<?> schema) {
        return Json31.mapper().writeValueAsString(schema);
    }

    private static boolean same(Schema<?> schema, String json) {
        JsonMapper mapper = JsonMapper.shared();
        boolean same = mapper.readTree(written(schema)).equals(mapper.readTree(json));
        if (!same) {
            System.err.println("The schema is written as " + written(schema));
        }
        return same;
    }
}
