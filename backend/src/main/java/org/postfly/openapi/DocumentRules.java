package org.postfly.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springdoc.core.customizers.OpenApiCustomizer;

/**
 * What holds for every part of the API, said in the document once springdoc has read the
 * controllers:
 *
 * <ul>
 *   <li>An answer always has all of its fields. One that has nothing to say is {@code null}, and
 *       not left out. So every field of a schema that springdoc made from a class is required.
 *   <li>A field that points at a schema by its name says nothing else about itself.
 *   <li>Every operation can answer an error, and every error has one form.
 *   <li>The schemas that the features declare ({@link ApiSchemas}) are part of the document.
 *   <li>The paths and the schemas are in the order of their names, and not in the order in which
 *       Spring found the controllers, so that the document is the same wherever it is written.
 * </ul>
 */
final class DocumentRules implements OpenApiCustomizer {

    /** The name of the schema of an error. */
    static final String ERROR = "ApiError";

    static final String ERROR_DESCRIPTION =
            "An error. Every error of the API has this form, whatever its status.";

    private static final String API = "/api/";
    private static final String JSON = "application/json";

    private final List<ApiSchemas> declared;

    DocumentRules(List<ApiSchemas> declared) {
        this.declared = List.copyOf(declared);
    }

    @Override
    public void customise(OpenAPI document) {
        if (document.getComponents() == null) {
            document.setComponents(new Components());
        }
        Components components = document.getComponents();
        @SuppressWarnings("rawtypes")
        Map<String, Schema> schemas = new TreeMap<>();
        if (components.getSchemas() != null) {
            components.getSchemas().values().forEach(DocumentRules::tidy);
            schemas.putAll(components.getSchemas());
        }
        add(schemas, ERROR, error());
        for (ApiSchemas feature : declared) {
            feature.schemas().forEach((name, schema) -> add(schemas, name, schema));
        }
        components.setSchemas(schemas);

        Paths inOrder = new Paths();
        if (document.getPaths() != null) {
            new TreeMap<>(document.getPaths()).forEach(inOrder::addPathItem);
        }
        inOrder.forEach((path, item) ->
                item.readOperations().forEach(operation -> describe(path, operation)));
        document.setPaths(inOrder);
        // The operations name their tags. A list of them here would be in the order in which
        // Spring found the controllers.
        document.setTags(null);
    }

    /** A schema that springdoc made from a class: every field is required. */
    private static void tidy(Schema<?> schema) {
        if (schema.getProperties() == null) {
            return;
        }
        schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
        for (Schema<?> field : schema.getProperties().values()) {
            if (field.get$ref() != null) {
                // springdoc leaves the type of the Java field next to the name.
                field.setType(null);
                field.setTypes(null);
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void add(Map<String, Schema> schemas, String name, Schema<?> schema) {
        if (schemas.putIfAbsent(name, schema) != null) {
            throw new IllegalStateException(
                    "The OpenAPI document has two schemas with the name " + name);
        }
    }

    private static void describe(String path, Operation operation) {
        operation.setTags(List.of(tagOf(path)));
        if (operation.getResponses() == null) {
            operation.setResponses(new ApiResponses());
        }
        operation
                .getResponses()
                .setDefault(
                        new ApiResponse()
                                .description(ERROR_DESCRIPTION)
                                .content(
                                        new Content()
                                                .addMediaType(
                                                        JSON,
                                                        new MediaType()
                                                                .schema(ApiSchema.named(ERROR)))));
    }

    /**
     * The part of the API that a path belongs to: {@code sources} for {@code /api/sources/{id}}.
     */
    private static String tagOf(String path) {
        String rest = path.startsWith(API) ? path.substring(API.length()) : path.substring(1);
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }

    /** The form of {@code ApiError}, which is written by hand in places that have no controller. */
    private static Schema<?> error() {
        return ApiSchema.fields()
                .required(
                        "error",
                        ApiSchema.fields()
                                .required("code", ApiSchema.text())
                                .required("message", ApiSchema.text())
                                .required("details", ApiSchema.anyObject())
                                .schema())
                .schema();
    }
}
