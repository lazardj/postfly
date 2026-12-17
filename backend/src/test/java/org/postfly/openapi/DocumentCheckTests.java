package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postfly.openapi.DocumentCheck.Exchange;
import tools.jackson.databind.json.JsonMapper;

/**
 * The check that holds a request and its answer against the OpenAPI document, here with a small
 * document of its own: what it lets through, and what it says about the rest.
 */
class DocumentCheckTests {

    private static final String JSON = "application/json";
    private static final String ERROR =
            "{\"error\": {\"code\": \"not_found\", \"message\": \"Nothing.\", \"details\": {}}}";
    private static final String THING = "{\"id\": 1, \"name\": null}";

    private static final String DOCUMENT =
            """
            {"paths": {
              "/api/things": {
                "get": {
                  "parameters": [
                    {"name": "limit", "in": "query", "schema": {"type": "integer", "maximum": 9}},
                    {"name": "q", "in": "query", "schema": {"type": "string"}},
                    {"name": "kind", "in": "query",
                     "schema": {"$ref": "#/components/schemas/Kind"}},
                    {"name": "X-Trace", "in": "header", "schema": {"type": "string"}}],
                  "responses": {
                    "200": {"content": {"application/json": {"schema": {"type": "array",
                        "items": {"$ref": "#/components/schemas/Thing"}}}}},
                    "default": {"content": {"application/json": {"schema":
                        {"$ref": "#/components/schemas/ApiError"}}}}}},
                "post": {
                  "requestBody": {"required": true, "content": {"application/json": {"schema":
                      {"$ref": "#/components/schemas/NewThing"}}}},
                  "responses": {
                    "201": {"content": {"application/json": {"schema":
                        {"$ref": "#/components/schemas/Thing"}}}},
                    "default": {"content": {"application/json": {"schema":
                        {"$ref": "#/components/schemas/ApiError"}}}}}}},
              "/api/things/{id}": {
                "delete": {
                  "responses": {
                    "204": {"description": "No Content"},
                    "default": {"content": {"application/json": {"schema":
                        {"$ref": "#/components/schemas/ApiError"}}}}}}},
              "/api/things/{id}/file": {
                "get": {
                  "responses": {
                    "200": {"content": {"application/octet-stream": {"schema":
                        {"type": "string", "format": "binary"}}}}}}},
              "/api/things/{id}/again": {
                "post": {
                  "requestBody": {"content": {"application/json": {"schema":
                      {"$ref": "#/components/schemas/NewThing"}}}},
                  "responses": {
                    "200": {"content": {"application/json": {"schema":
                        {"$ref": "#/components/schemas/Thing"}}}}}}}
             },
             "components": {"schemas": {
               "Kind": {"type": "string", "enum": ["big", "small"]},
               "Thing": {"type": "object", "required": ["id", "name"], "properties": {
                   "id": {"type": "integer"}, "name": {"type": ["string", "null"]}}},
               "NewThing": {"type": "object", "additionalProperties": false, "properties": {
                   "name": {"type": "string"}}},
               "ApiError": {"type": "object", "required": ["error"], "properties": {"error": {
                   "type": "object", "required": ["code", "message", "details"], "properties": {
                   "code": {"type": "string"}, "message": {"type": "string"},
                   "details": {"type": "object"}}}}}
             }}}
            """;

    private final DocumentCheck check =
            new DocumentCheck(JsonMapper.builder().build().readTree(DOCUMENT));

    // What agrees

    @Test
    void successWithABodyThatFitsAgrees() {
        assertThat(problems(get("/api/things", 200, "[" + THING + ", " + THING + "]"))).isEmpty();
        assertThat(problems(get("/api/things", 200, "[]"))).isEmpty();
    }

    @Test
    void contentTypeOfAnAnswerCanSayItsCharacterSet() {
        Exchange exchange =
                new Exchange(
                        "GET",
                        "/api/things",
                        "/api/things",
                        Map.of(),
                        "",
                        200,
                        "application/json;charset=UTF-8",
                        "[]");

        assertThat(problems(exchange)).isEmpty();
    }

    @Test
    void successWithoutABodyAgreesWhereTheDocumentHasNone() {
        assertThat(problems(exchange("DELETE", "/api/things/7", "/api/things/{id}", 204, null, "")))
                .isEmpty();
    }

    @Test
    void bytesAreNotHeldAgainstASchema() {
        Exchange exchange =
                new Exchange(
                        "GET",
                        "/api/things/7/file",
                        "/api/things/{id}/file",
                        Map.of(),
                        "",
                        200,
                        "application/octet-stream",
                        "\u0000\u0001 no JSON");

        assertThat(problems(exchange)).isEmpty();
    }

    @Test
    void requestWithParametersAndABodyThatTheDocumentHasAgrees() {
        assertThat(problems(query(Map.of("limit", "9", "q", "5", "kind", "big"), 200, "[]")))
                .as("a number can be the text that a parameter takes")
                .isEmpty();
        assertThat(problems(post("{\"name\": \"a\"}", 201, THING))).isEmpty();
        assertThat(problems(post("{}", 201, THING))).isEmpty();
    }

    @Test
    void bodyThatCanBeLeftOutCanBeLeftOutOrNull() {
        for (String sent : List.of("", "null", " null ", "{\"name\": \"a\"}")) {
            assertThat(problems(again(sent))).as("sent: '%s'", sent).isEmpty();
        }
    }

    @Test
    void urlThatTakesNoBodyTakesAnEmptyObjectAsWell() {
        for (String sent : List.of("", "{}", " { } ", "null")) {
            Exchange exchange =
                    new Exchange(
                            "DELETE",
                            "/api/things/7",
                            "/api/things/{id}",
                            Map.of(),
                            sent,
                            204,
                            null,
                            "");

            assertThat(problems(exchange)).as("sent: '%s'", sent).isEmpty();
        }
    }

    @Test
    void errorInTheOneFormAgreesWhateverTheRequestWas() {
        assertThat(problems(get("/api/things", 400, ERROR))).isEmpty();
        assertThat(problems(post("no JSON at all", 400, ERROR)))
                .as("what a refused request sent is not held against the document")
                .isEmpty();
        assertThat(problems(query(Map.of("unknown", "x"), 400, ERROR))).isEmpty();
        assertThat(problems(exchange("GET", "/api/nothing", null, 404, JSON, ERROR)))
                .as("a URL that has no handler")
                .isEmpty();
        assertThat(problems(exchange("PUT", "/api/things", "/api/things", 405, JSON, ERROR)))
                .as("a method that the document does not have for the path")
                .isEmpty();
    }

    @Test
    void requestThatDoesNotGoToTheApiIsNotChecked() {
        assertThat(problems(exchange("POST", "/in/orders", "/in/{slug}", 200, JSON, "{}")))
                .isEmpty();
        assertThat(problems(exchange("GET", "/", null, 200, "text/html", "<html>"))).isEmpty();
        assertThat(problems(exchange("GET", "/apiary", null, 200, "text/html", "<html>")))
                .isEmpty();
    }

    @Test
    void documentItselfIsNotInTheDocument() {
        for (String url : DocumentCheck.OWN_URLS) {
            assertThat(problems(exchange("GET", url, url, 200, JSON, "{}"))).isEmpty();
        }
    }

    @Test
    void headIsAnsweredLikeGetAndWithoutABody() {
        assertThat(problems(exchange("HEAD", "/api/things", "/api/things", 200, JSON, "")))
                .isEmpty();
        assertThat(problems(exchange("HEAD", "/api/nothing", null, 404, null, ""))).isEmpty();
        assertThat(problems(exchange("HEAD", "/api/things", "/api/things", 201, JSON, "")))
                .as("a status that the GET does not have")
                .hasSize(1);
        assertThat(problems(exchange("HEAD", "/api/things/7", "/api/things/{id}", 204, null, "")))
                .as("a path that has no GET")
                .containsExactly(
                        "HEAD /api/things/7 (204): The document has no operation for this"
                                + " request, which was a success.");
    }

    // What does not agree

    @Test
    void successOfAnOperationThatTheDocumentDoesNotHaveIsAProblem() {
        assertThat(problems(exchange("GET", "/api/other", "/api/other", 200, JSON, "{}")))
                .containsExactly(
                        "GET /api/other (200): The document has no operation for this request,"
                                + " which was a success.");
        assertThat(problems(exchange("PUT", "/api/things", "/api/things", 200, JSON, "{}")))
                .as("the path is there, the method is not")
                .hasSize(1);
        assertThat(problems(exchange("GET", "/api/things", null, 200, JSON, "[]")))
                .as("no handler took it")
                .hasSize(1);
    }

    @Test
    void successWithAStatusThatTheDocumentDoesNotNameIsAProblem() {
        assertThat(problems(get("/api/things", 201, "[]")))
                .containsExactly(
                        "GET /api/things (201): The document does not have this status for the"
                                + " operation.");
        assertThat(problems(get("/api/things", 204, ""))).hasSize(1);
    }

    @Test
    void answerThatDoesNotFitItsSchemaIsAProblem() {
        assertThat(problems(get("/api/things", 200, "[{\"id\": 1}]")))
                .containsExactly(
                        "GET /api/things (200): The answer does not fit the document. $[0]: has no"
                                + " name");
        assertThat(problems(get("/api/things", 200, "[{\"id\": \"1\", \"name\": 5}]")))
                .as("every problem is named")
                .hasSize(2);
        assertThat(problems(post("{}", 201, "[]"))).hasSize(1);
    }

    @Test
    void answerThatIsNotJsonWhereTheDocumentHasJsonIsAProblem() {
        assertThat(problems(exchange("GET", "/api/things", "/api/things", 200, "text/html", "[]")))
                .containsExactly(
                        "GET /api/things (200): The answer is text/html, and the document has"
                                + " application/json.");
        assertThat(problems(exchange("GET", "/api/things", "/api/things", 200, null, "[]")))
                .as("an answer that does not say what it is")
                .hasSize(1);
        assertThat(problems(get("/api/things", 200, "[")))
                .containsExactly("GET /api/things (200): The answer is not JSON.");
    }

    @Test
    void bodyWhereTheDocumentHasNoneIsAProblem() {
        assertThat(
                        problems(
                                exchange(
                                        "DELETE",
                                        "/api/things/7",
                                        "/api/things/{id}",
                                        204,
                                        JSON,
                                        "{}")))
                .containsExactly(
                        "DELETE /api/things/7 (204): The answer has a body, and the document says"
                                + " that it has none.");
    }

    @Test
    void parameterThatTheDocumentDoesNotHaveIsAProblem() {
        assertThat(problems(query(Map.of("limt", "5"), 200, "[]")))
                .containsExactly(
                        "GET /api/things (200): The request has the query parameter limt, which"
                                + " the document does not have.");
        assertThat(problems(query(Map.of("X-Trace", "5"), 200, "[]")))
                .as("a header of that name is no query parameter")
                .hasSize(1);
    }

    @Test
    void parameterThatDoesNotFitItsSchemaIsAProblem() {
        assertThat(problems(query(Map.of("limit", "10"), 200, "[]")))
                .containsExactly(
                        "GET /api/things (200): The query parameter limit: $: is more than 9");
        assertThat(problems(query(Map.of("limit", "five"), 200, "[]")))
                .containsExactly(
                        "GET /api/things (200): The query parameter limit: $: is a string and not"
                                + " integer");
        assertThat(problems(query(Map.of("limit", "2.5"), 200, "[]"))).hasSize(1);
        assertThat(problems(query(Map.of("kind", "huge"), 200, "[]"))).hasSize(1);
    }

    @Test
    void bodyOfARequestThatDoesNotFitItsSchemaIsAProblem() {
        assertThat(problems(post("{\"name\": 5}", 201, THING)))
                .containsExactly(
                        "POST /api/things (201): The request body does not fit the document."
                                + " $.name: is a number and not string");
        assertThat(problems(post("{\"nam\": \"a\"}", 201, THING)))
                .as("a field that the document does not have")
                .hasSize(1);
        assertThat(problems(post("{", 201, THING)))
                .containsExactly("POST /api/things (201): The request body is not JSON.");
        assertThat(problems(again("[]"))).hasSize(1);
    }

    @Test
    void missingBodyThatTheDocumentNeedsIsAProblem() {
        for (String sent : List.of("", "null")) {
            assertThat(problems(post(sent, 201, THING)))
                    .as("sent: '%s'", sent)
                    .containsExactly(
                            "POST /api/things (201): The request has no body, and the document"
                                    + " says that it needs one.");
        }
    }

    @Test
    void bodyOfARequestWhereTheDocumentTakesNoneIsAProblem() {
        for (String sent : List.of("{\"a\": 1}", "[]", "5")) {
            Exchange exchange =
                    new Exchange(
                            "DELETE",
                            "/api/things/7",
                            "/api/things/{id}",
                            Map.of(),
                            sent,
                            204,
                            null,
                            "");

            assertThat(problems(exchange))
                    .as("sent: '%s'", sent)
                    .containsExactly(
                            "DELETE /api/things/7 (204): The request has a body, and the document"
                                    + " says that it takes none.");
        }
    }

    @Test
    void errorThatIsNotInTheOneFormIsAProblem() {
        assertThat(problems(get("/api/things", 400, "{\"error\": \"Bad Request\"}")))
                .containsExactly(
                        "GET /api/things (400): The answer does not fit the document. $.error: is"
                                + " a string and not object");
        assertThat(problems(exchange("GET", "/api/nothing", null, 404, JSON, "{}")))
                .as("a URL that has no handler")
                .containsExactly(
                        "GET /api/nothing (404): The answer does not fit the document. $: has no"
                                + " error");
        assertThat(problems(exchange("GET", "/api/things", "/api/things", 500, "text/html", "x")))
                .containsExactly("GET /api/things (500): The answer is text/html and not JSON.");
        assertThat(problems(get("/api/things", 401, ""))).hasSize(1);
        assertThat(problems(get("/api/things", 302, ""))).as("a redirect").hasSize(1);
        assertThat(problems(get("/api/things", 199, ERROR.replace("{}", "[]")))).hasSize(1);
    }

    @Test
    void errorOfAnOperationWithoutAnAnswerForErrorsIsAProblem() {
        assertThat(
                        problems(
                                exchange(
                                        "GET",
                                        "/api/things/7/file",
                                        "/api/things/{id}/file",
                                        404,
                                        JSON,
                                        ERROR)))
                .containsExactly(
                        "GET /api/things/7/file (404): The document has no answer for an error of"
                                + " this operation.");
    }

    @Test
    void statusAtTheEdgeOfSuccessIsASuccess() {
        // 200 and 299 are held against the operation, 199 and 300 against the form of an error.
        assertThat(problems(get("/api/things", 299, "[]")))
                .containsExactly(
                        "GET /api/things (299): The document does not have this status for the"
                                + " operation.");
        assertThat(problems(get("/api/things", 300, ERROR))).isEmpty();
        assertThat(problems(get("/api/things", 199, ERROR))).isEmpty();
    }

    private List<String> problems(Exchange exchange) {
        return check.problems(exchange);
    }

    private static Exchange get(String path, int status, String answered) {
        return exchange("GET", path, path, status, JSON, answered);
    }

    private static Exchange query(Map<String, String> query, int status, String answered) {
        return new Exchange("GET", "/api/things", "/api/things", query, "", status, JSON, answered);
    }

    private static Exchange post(String sent, int status, String answered) {
        return new Exchange(
                "POST", "/api/things", "/api/things", Map.of(), sent, status, JSON, answered);
    }

    private static Exchange again(String sent) {
        return new Exchange(
                "POST",
                "/api/things/7/again",
                "/api/things/{id}/again",
                Map.of(),
                sent,
                200,
                JSON,
                THING);
    }

    private static Exchange exchange(
            String method,
            String path,
            String pattern,
            int status,
            String contentType,
            String answered) {
        return new Exchange(method, path, pattern, Map.of(), "", status, contentType, answered);
    }
}
