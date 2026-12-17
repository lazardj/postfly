package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What {@link DocumentRules} makes of a document that springdoc wrote, here one made by hand. */
class DocumentRulesTests {

    private static final String ERROR_ANSWER =
            "{\"description\":\"An error. Every error of the API has this form, whatever its"
                    + " status.\",\"content\":{\"application/json\":{\"schema\":"
                    + "{\"$ref\":\"#/components/schemas/ApiError\"}}}}";

    @Test
    void everyFieldOfASchemaFromAClassIsRequired() {
        OpenAPI document =
                new OpenAPI()
                        .components(
                                new Components()
                                        .addSchemas(
                                                "Thing",
                                                object().addProperty("id", text())
                                                        .addProperty("name", textOrNull())));

        JsonNode thing = schemas(ruled(document)).get("Thing");

        assertThat(thing.get("required").toString()).isEqualTo("[\"id\",\"name\"]");
        assertThat(thing.get("properties").get("name").toString())
                .as("a field that can be null is still there")
                .isEqualTo("{\"type\":[\"string\",\"null\"]}");
    }

    @Test
    void schemaWithoutFieldsIsLeftAsItIs() {
        OpenAPI document = new OpenAPI().components(new Components().addSchemas("Word", text()));

        assertThat(schemas(ruled(document)).get("Word").toString())
                .isEqualTo("{\"type\":\"string\"}");
    }

    @Test
    void fieldThatPointsAtASchemaKeepsNothingButTheName() {
        Schema<Object> pointer = text();
        pointer.set$ref("#/components/schemas/Word");
        OpenAPI document =
                new OpenAPI()
                        .components(
                                new Components()
                                        .addSchemas("Word", text())
                                        .addSchemas(
                                                "Thing", object().addProperty("word", pointer)));

        assertThat(schemas(ruled(document)).get("Thing").get("properties").get("word").toString())
                .isEqualTo("{\"$ref\":\"#/components/schemas/Word\"}");
    }

    @Test
    void formOfAnErrorIsAddedToEveryDocument() {
        JsonNode error = schemas(ruled(new OpenAPI())).get("ApiError");

        assertThat(error)
                .isEqualTo(
                        JsonMapper.shared()
                                .readTree(
                                        """
                                        {"type": "object", "additionalProperties": false,
                                         "required": ["error"],
                                         "properties": {"error": {
                                           "type": "object", "additionalProperties": false,
                                           "required": ["code", "details", "message"],
                                           "properties": {
                                             "code": {"type": "string"},
                                             "message": {"type": "string"},
                                             "details": {"type": "object",
                                                         "additionalProperties": true}}}}}
                                        """));
    }

    @Test
    void everyOperationAnswersTheErrorNextToWhatItAnswersAnyway() {
        OpenAPI document =
                new OpenAPI()
                        .paths(
                                new Paths()
                                        .addPathItem(
                                                "/api/things",
                                                new PathItem()
                                                        .get(answering("200"))
                                                        .post(new Operation()))
                                        .addPathItem(
                                                "/api/things/{id}",
                                                new PathItem().delete(answering("204"))));

        JsonNode paths = ruled(document).get("paths");

        assertThat(paths.get("/api/things").get("get").get("responses").propertyNames())
                .containsExactly("200", "default");
        assertThat(paths.get("/api/things").get("get").get("responses").get("default").toString())
                .isEqualTo(ERROR_ANSWER);
        assertThat(paths.get("/api/things").get("post").get("responses").toString())
                .as("an operation that had no answers yet")
                .isEqualTo("{\"default\":" + ERROR_ANSWER + "}");
        assertThat(
                        paths.get("/api/things/{id}")
                                .get("delete")
                                .get("responses")
                                .get("default")
                                .toString())
                .isEqualTo(ERROR_ANSWER);
    }

    @Test
    void operationIsFiledUnderThePartOfTheApiThatItsUrlNames() {
        // What springdoc names an operation after, when nothing tells it otherwise.
        Operation ofAController = answering("200").addTagsItem("thing-controller");
        OpenAPI document =
                new OpenAPI()
                        .paths(
                                new Paths()
                                        .addPathItem(
                                                "/api/things", new PathItem().get(ofAController))
                                        .addPathItem(
                                                "/api/things/{id}/parts",
                                                new PathItem().get(answering("200")))
                                        .addPathItem(
                                                "/api/api-keys/{id}",
                                                new PathItem().delete(answering("204")))
                                        .addPathItem(
                                                "/elsewhere", new PathItem().get(answering("200"))))
                        .tags(List.of(new Tag().name("thing-controller")));

        JsonNode ruled = ruled(document);
        JsonNode paths = ruled.get("paths");

        assertThat(paths.get("/api/things").get("get").get("tags").toString())
                .as("in place of the tag that was there")
                .isEqualTo("[\"things\"]");
        assertThat(paths.get("/api/things/{id}/parts").get("get").get("tags").toString())
                .isEqualTo("[\"things\"]");
        assertThat(paths.get("/api/api-keys/{id}").get("delete").get("tags").toString())
                .isEqualTo("[\"api-keys\"]");
        assertThat(paths.get("/elsewhere").get("get").get("tags").toString())
                .as("a path outside the API, which the document does not have")
                .isEqualTo("[\"elsewhere\"]");
        assertThat(ruled.has("tags")).as("the list of tags").isFalse();
    }

    @Test
    void declaredSchemasAreAddedAsTheyAre() {
        ApiSchemas feature =
                () ->
                        Map.of(
                                "NewThing",
                                ApiSchema.fields().optional("name", ApiSchema.text()).schema());

        JsonNode added = schemas(ruled(new OpenAPI(), feature)).get("NewThing");

        assertThat(added.toString())
                .as("no field of it becomes required")
                .isEqualTo(
                        "{\"type\":\"object\",\"additionalProperties\":false,"
                                + "\"properties\":{\"name\":{\"type\":\"string\"}}}");
    }

    @Test
    void nameCanBeInTheDocumentOnce() {
        ApiSchemas thing = () -> Map.of("Thing", ApiSchema.text());
        ApiSchemas error = () -> Map.of("ApiError", ApiSchema.text());
        OpenAPI withAClass =
                new OpenAPI().components(new Components().addSchemas("Thing", object()));

        assertThatThrownBy(() -> ruled(withAClass, thing))
                .as("a class and a declared schema")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The OpenAPI document has two schemas with the name Thing");
        assertThatThrownBy(() -> ruled(new OpenAPI(), thing, thing))
                .as("two features")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ruled(new OpenAPI(), error))
                .as("a feature and the error")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ApiError");
    }

    @Test
    void pathsAndSchemasAreInTheOrderOfTheirNames() {
        ApiSchemas feature = () -> Map.of("Alpha", ApiSchema.text(), "Zulu", ApiSchema.text());
        OpenAPI document =
                new OpenAPI()
                        .components(
                                new Components()
                                        .addSchemas("Mike", object())
                                        .addSchemas("Bravo", object()))
                        .paths(
                                new Paths()
                                        .addPathItem(
                                                "/api/zulu", new PathItem().get(answering("200")))
                                        .addPathItem("/api/alpha/{id}", new PathItem())
                                        .addPathItem("/api/alpha", new PathItem()));

        JsonNode ruled = ruled(document, feature);

        assertThat(ruled.get("paths").propertyNames())
                .containsExactly("/api/alpha", "/api/alpha/{id}", "/api/zulu");
        assertThat(schemas(ruled).propertyNames())
                .containsExactly("Alpha", "ApiError", "Bravo", "Mike", "Zulu");
    }

    @Test
    void documentWithoutPathsOrSchemasGetsTheErrorAndNoPaths() {
        JsonNode ruled = ruled(new OpenAPI());

        assertThat(schemas(ruled).propertyNames()).containsExactly("ApiError");
        assertThat(ruled.path("paths").isEmpty()).isTrue();
    }

    @Test
    void rulesCanBeAppliedToADocumentAgain() {
        // springdoc writes the document anew for every language that asks for it.
        ApiSchemas feature = () -> Map.of("NewThing", ApiSchema.fields().schema());
        DocumentRules rules = new DocumentRules(List.of(feature));
        OpenAPI first = new OpenAPI().components(new Components().addSchemas("Thing", object()));
        OpenAPI second = new OpenAPI().components(new Components().addSchemas("Thing", object()));

        rules.customise(first);
        rules.customise(second);

        assertThat(written(second)).isEqualTo(written(first));
    }

    private static JsonNode ruled(OpenAPI document, ApiSchemas... declared) {
        new DocumentRules(List.of(declared)).customise(document);
        return written(document);
    }

    /** The document as it is served: written by the mapper that springdoc writes with. */
    private static JsonNode written(OpenAPI document) {
        return JsonMapper.shared().readTree(Json31.mapper().writeValueAsString(document));
    }

    private static JsonNode schemas(JsonNode document) {
        return document.get("components").get("schemas");
    }

    private static Operation answering(String status) {
        return new Operation()
                .responses(new ApiResponses().addApiResponse(status, new ApiResponse()));
    }

    private static Schema<Object> object() {
        Schema<Object> schema = new Schema<>();
        schema.addType("object");
        return schema;
    }

    private static Schema<Object> text() {
        Schema<Object> schema = new Schema<>();
        schema.addType("string");
        return schema;
    }

    private static Schema<Object> textOrNull() {
        Schema<Object> schema = text();
        schema.addType("null");
        return schema;
    }
}
