package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.postfly.ApiAnswers;
import org.postfly.TestAdmin;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/** The OpenAPI document as the application serves it, for the tests that read it. */
public final class ServedDocument {

    public static final String URL = "/api/openapi.json";

    private static final String REFERENCE = "#/components/schemas/";

    private ServedDocument() {}

    /**
     * @param session the cookie of someone who is signed in
     */
    public static JsonNode read(MockMvcTester mvc, Cookie session) {
        MvcTestResult result = TestAdmin.signedIn(mvc.get().uri(URL), session).exchange();
        assertThat(result).as("the document is served").hasStatus(HttpStatus.OK);
        return ApiAnswers.bodyOf(result);
    }

    /**
     * One operation of the document.
     *
     * @param method in capitals, as in a request
     * @param says what the document has for it
     */
    public record Operation(String method, String path, JsonNode says) {

        public String id() {
            return says.path("operationId").stringValue("");
        }

        /** The method and the path, as a log would write them. */
        public String line() {
            return method + " " + path;
        }

        /** The names of the query parameters that the operation takes. */
        public Set<String> queryParameters() {
            Set<String> names = new TreeSet<>();
            for (JsonNode parameter : says.path("parameters")) {
                if (parameter.path("in").stringValue("").equals("query")) {
                    names.add(parameter.path("name").stringValue());
                }
            }
            return names;
        }

        /**
         * @return the name of the schema of the request body, or {@code null} if the operation
         *     takes no body
         */
        public String bodySchema() {
            JsonNode reference =
                    says.path("requestBody")
                            .path("content")
                            .path("application/json")
                            .path("schema")
                            .get("$ref");
            return reference == null ? null : nameIn(reference.stringValue());
        }
    }

    public static List<Operation> operationsOf(JsonNode document) {
        List<Operation> operations = new ArrayList<>();
        for (Map.Entry<String, JsonNode> path : document.path("paths").properties()) {
            for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
                operations.add(
                        new Operation(
                                method.getKey().toUpperCase(Locale.ROOT),
                                path.getKey(),
                                method.getValue()));
            }
        }
        return operations;
    }

    /** The operation with this id. */
    public static Operation operation(JsonNode document, String id) {
        List<Operation> found =
                operationsOf(document).stream().filter(one -> one.id().equals(id)).toList();
        assertThat(found).as("the operation %s", id).hasSize(1);
        return found.get(0);
    }

    /** The names of the schemas that something inside this part of the document points at. */
    public static Set<String> namedIn(JsonNode part) {
        Set<String> names = new TreeSet<>();
        collect(part, names);
        return names;
    }

    private static void collect(JsonNode node, Set<String> names) {
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                if (field.getKey().equals("$ref")) {
                    names.add(nameIn(field.getValue().stringValue()));
                } else {
                    collect(field.getValue(), names);
                }
            }
        } else if (node.isArray()) {
            node.forEach(entry -> collect(entry, names));
        }
    }

    private static String nameIn(String reference) {
        assertThat(reference).startsWith(REFERENCE);
        return reference.substring(REFERENCE.length());
    }
}
