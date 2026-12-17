package org.postfly.openapi;

import io.swagger.v3.oas.models.media.Schema;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Builds the schemas of the OpenAPI document that no class stands for: what a request can name,
 * which the code reads field by field ({@code JsonFields}), and the settings that are stored as
 * JSON.
 *
 * <p>The methods have the names of the ones that read a field, so that a schema reads like the code
 * that it describes: {@code text}, {@code truth}, {@code wholeNumber}, {@code time}.
 *
 * <p>Every call gives a new schema. A schema that is used in two places is given a name ({@link
 * ApiSchemas}) and referred to by it ({@link #named}).
 */
public final class ApiSchema {

    private static final String NULL = "null";
    private static final String REFERENCE = "#/components/schemas/";

    private ApiSchema() {}

    public static Schema<?> text() {
        return of("string");
    }

    /** Text that is one of a few words. */
    public static Schema<?> oneOf(List<String> words) {
        Schema<Object> schema = of("string");
        schema.setEnum(new ArrayList<>(words));
        return schema;
    }

    /** An id, which is a UUID written as text. */
    public static Schema<?> id() {
        return of("string").format("uuid");
    }

    /** A moment, written as text the way ISO 8601 has it with its time zone. */
    public static Schema<?> time() {
        return of("string").format("date-time");
    }

    public static Schema<?> truth() {
        return of("boolean");
    }

    public static Schema<?> wholeNumber(int min, int max) {
        return of("integer").minimum(BigDecimal.valueOf(min)).maximum(BigDecimal.valueOf(max));
    }

    public static Schema<?> number(int min, int max) {
        return of("number").minimum(BigDecimal.valueOf(min)).maximum(BigDecimal.valueOf(max));
    }

    /** Any JSON value, also {@code null}. */
    public static Schema<?> anything() {
        return new Schema<>();
    }

    /** A JSON object that can have any fields. */
    public static Schema<?> anyObject() {
        return of("object").additionalProperties(true);
    }

    /** A JSON object whose fields can have any names, and values of one kind. */
    public static Schema<?> mapOf(Schema<?> values) {
        return of("object").additionalProperties(values);
    }

    public static Schema<?> listOf(Schema<?> entries) {
        return of("array").items(entries);
    }

    /** The schema that the document has under this name. */
    public static Schema<?> named(String name) {
        return new Schema<>().$ref(REFERENCE + name);
    }

    /** The same schema, for a value that can also be {@code null}. */
    public static Schema<?> orNull(Schema<?> schema) {
        if (schema.get$ref() != null) {
            return new Schema<>().oneOf(List.of(schema, of(NULL)));
        }
        Set<String> types = schema.getTypes();
        if (types == null) {
            // It takes anything already.
            return schema;
        }
        Set<String> withNull = new LinkedHashSet<>(types);
        withNull.add(NULL);
        schema.setTypes(withNull);
        return schema;
    }

    /** A JSON object with the fields that are added to it, and no others. */
    public static Fields fields() {
        return new Fields();
    }

    private static Schema<Object> of(String type) {
        Schema<Object> schema = new Schema<>();
        schema.addType(type);
        return schema;
    }

    /** The fields of a JSON object, in the order in which they are added. */
    public static final class Fields {

        private final Schema<Object> schema = of("object");

        private Fields() {
            schema.setAdditionalProperties(false);
        }

        /** A field that has to be there. */
        public Fields required(String name, Schema<?> value) {
            schema.addRequiredItem(name);
            return optional(name, value);
        }

        /** A field that can be left out. */
        public Fields optional(String name, Schema<?> value) {
            if (schema.getProperties() != null && schema.getProperties().containsKey(name)) {
                throw new IllegalArgumentException("The field " + name + " is there twice");
            }
            schema.addProperty(name, value);
            return this;
        }

        public Schema<?> schema() {
            return schema;
        }
    }
}
