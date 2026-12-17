package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.Schema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a feature declares for the OpenAPI document ({@link ApiSchemas}), read the way the document
 * has it, for the tests that hold it against the code of the feature.
 */
public final class DeclaredSchemas {

    private final Map<String, Schema<?>> schemas;

    public DeclaredSchemas(ApiSchemas feature) {
        this.schemas = feature.schemas();
    }

    public Set<String> names() {
        return new TreeSet<>(schemas.keySet());
    }

    /** The schema as the document has it: written by the mapper that springdoc writes with. */
    public JsonNode written(String name) {
        assertThat(schemas).as("the declared schemas").containsKey(name);
        return JsonMapper.shared().readTree(Json31.mapper().writeValueAsString(schemas.get(name)));
    }

    /** The names of the fields that the schema has. */
    public Set<String> fieldsOf(String name) {
        return new TreeSet<>(written(name).path("properties").propertyNames());
    }

    /** The names of the fields that have to be there. */
    public Set<String> requiredOf(String name) {
        Set<String> required = new TreeSet<>();
        written(name).path("required").forEach(field -> required.add(field.stringValue()));
        return required;
    }

    /** The names of the fields that take {@code null}. */
    public Set<String> takingNull(String name) {
        Set<String> fields = new TreeSet<>();
        for (Map.Entry<String, JsonNode> field : written(name).path("properties").properties()) {
            if (takesNull(field.getValue())) {
                fields.add(field.getKey());
            }
        }
        return fields;
    }

    /** Whether a request with a field that the schema does not have is one that does not fit. */
    public boolean takesNoOtherFields(String name) {
        JsonNode others = written(name).get("additionalProperties");
        return others != null && others.isBoolean() && !others.booleanValue();
    }

    /** The words that a schema of a few words has, in their order. */
    public List<String> wordsOf(String name) {
        List<String> words = new ArrayList<>();
        written(name).path("enum").forEach(word -> words.add(word.stringValue()));
        return words;
    }

    private static boolean takesNull(JsonNode schema) {
        if (schema.isEmpty()) {
            // It takes anything.
            return true;
        }
        for (JsonNode type : schema.path("type")) {
            if (type.stringValue().equals("null")) {
                return true;
            }
        }
        for (JsonNode alternative : schema.path("oneOf")) {
            if (alternative.path("type").stringValue("").equals("null")) {
                return true;
            }
        }
        return false;
    }
}
