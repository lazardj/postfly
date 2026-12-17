package org.postfly.openapi;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.DecimalNode;
import tools.jackson.databind.node.StringNode;

/**
 * Holds a request to the API and its answer against the OpenAPI document, and says where the two do
 * not agree. The web app's client is generated from the document, so the document must not say
 * anything that the API does not do:
 *
 * <ul>
 *   <li>An answer that is no success is an error in the one form that the document has for it.
 *   <li>A success comes from an operation that the document has, with a status that the document
 *       names for it, and its body fits the schema of that status.
 *   <li>What a request sent, and was answered with a success for, is something that the document
 *       says the operation takes: its query parameters and its body.
 * </ul>
 *
 * <p>The other direction is not checked here: that the API refuses what the document does not have.
 * The tests of each feature hold the fields of its schemas against the fields that its code reads.
 */
final class DocumentCheck {

    /** The URLs of the document itself, which is not in the document. */
    static final Set<String> OWN_URLS = Set.of("/api/openapi.json", "/api/openapi.json.yaml");

    private static final String API = "/api/";
    private static final String JSON = "application/json";

    private final JsonMapper json = JsonMapper.builder().build();
    private final JsonNode document;
    private final SchemaCheck schemas;

    DocumentCheck(JsonNode document) {
        this.document = document;
        this.schemas = new SchemaCheck(document);
    }

    /**
     * A request and its answer.
     *
     * @param pattern the path of the handler that took the request, with its variables in braces,
     *     as the document has it: {@code /api/sources/{id}}. {@code null} if no handler took it.
     * @param query the query parameters with their first values
     * @param sent the body of the request, empty if it had none
     * @param contentType the content type of the answer, or {@code null}
     * @param answered the body of the answer, empty if it had none
     */
    record Exchange(
            String method,
            String path,
            String pattern,
            Map<String, String> query,
            String sent,
            int status,
            String contentType,
            String answered) {}

    /**
     * @return where the exchange and the document do not agree. Empty if they agree, and for a
     *     request that did not go to the API.
     */
    List<String> problems(Exchange exchange) {
        if (!exchange.path().startsWith(API) || OWN_URLS.contains(exchange.path())) {
            return List.of();
        }
        List<String> problems = new ArrayList<>();
        JsonNode operation = operationOf(exchange);
        if (exchange.status() < 200 || exchange.status() > 299) {
            checkError(operation, exchange, problems);
        } else if (operation == null) {
            problems.add("The document has no operation for this request, which was a success.");
        } else {
            checkSuccess(operation, exchange, problems);
            checkQuery(operation, exchange, problems);
            checkSent(operation, exchange, problems);
        }
        return problems.stream().map(problem -> describe(exchange) + ": " + problem).toList();
    }

    private static String describe(Exchange exchange) {
        return "%s %s (%d)".formatted(exchange.method(), exchange.path(), exchange.status());
    }

    private JsonNode operationOf(Exchange exchange) {
        if (exchange.pattern() == null) {
            return null;
        }
        // Spring answers HEAD wherever there is a GET, with the answer of the GET and no body.
        String method = isHead(exchange) ? "get" : exchange.method().toLowerCase(Locale.ROOT);
        return document.path("paths").path(exchange.pattern()).get(method);
    }

    private static boolean isHead(Exchange exchange) {
        return exchange.method().equals("HEAD");
    }

    private void checkError(JsonNode operation, Exchange exchange, List<String> problems) {
        if (isHead(exchange)) {
            // An answer to HEAD has no body, whatever it would say.
            return;
        }
        JsonNode schema;
        if (operation == null) {
            // Turned away before it reached a handler, or sent to a URL that has none.
            schema = schemas.named(DocumentRules.ERROR);
        } else {
            schema =
                    operation
                            .path("responses")
                            .path("default")
                            .path("content")
                            .path(JSON)
                            .get("schema");
            if (schema == null) {
                problems.add("The document has no answer for an error of this operation.");
                return;
            }
        }
        checkJson("The answer", schema, exchange.contentType(), exchange.answered(), problems);
    }

    private void checkSuccess(JsonNode operation, Exchange exchange, List<String> problems) {
        JsonNode response = operation.path("responses").get(String.valueOf(exchange.status()));
        if (response == null) {
            problems.add("The document does not have this status for the operation.");
            return;
        }
        if (isHead(exchange)) {
            return;
        }
        JsonNode content = response.get("content");
        if (content == null || content.isEmpty()) {
            if (!exchange.answered().isEmpty()) {
                problems.add("The answer has a body, and the document says that it has none.");
            }
            return;
        }
        String type = withoutParameters(exchange.contentType());
        JsonNode ofThisType = type == null ? null : content.get(type);
        if (ofThisType == null) {
            problems.add(
                    "The answer is %s, and the document has %s."
                            .formatted(type, String.join(", ", content.propertyNames())));
            return;
        }
        if (type.equals(JSON)) {
            checkJson(
                    "The answer",
                    ofThisType.get("schema"),
                    exchange.contentType(),
                    exchange.answered(),
                    problems);
        }
    }

    private void checkQuery(JsonNode operation, Exchange exchange, List<String> problems) {
        for (Map.Entry<String, String> sent : exchange.query().entrySet()) {
            JsonNode schema = null;
            for (JsonNode parameter : operation.path("parameters")) {
                if (parameter.path("in").stringValue("").equals("query")
                        && parameter.path("name").stringValue("").equals(sent.getKey())) {
                    schema = parameter.get("schema");
                }
            }
            if (schema == null) {
                problems.add(
                        "The request has the query parameter %s, which the document does not have."
                                .formatted(sent.getKey()));
                continue;
            }
            for (String problem : problemsOfAParameter(schema, sent.getValue())) {
                problems.add("The query parameter %s: %s".formatted(sent.getKey(), problem));
            }
        }
    }

    /**
     * A query parameter is text, also where its schema asks for a number. So text that reads as a
     * number fits if it fits as the number or as the text.
     */
    private List<String> problemsOfAParameter(JsonNode schema, String text) {
        List<String> asText = schemas.problems(schema, StringNode.valueOf(text));
        if (asText.isEmpty()) {
            return asText;
        }
        try {
            return schemas.problems(schema, DecimalNode.valueOf(new BigDecimal(text)));
        } catch (NumberFormatException e) {
            return asText;
        }
    }

    private void checkSent(JsonNode operation, Exchange exchange, List<String> problems) {
        JsonNode body = operation.get("requestBody");
        String sent = exchange.sent().strip();
        boolean nothing = sent.isEmpty() || sent.equals("null");
        if (body == null) {
            // A URL that takes no fields takes an empty object as well.
            if (!nothing && !sent.replaceAll("\\s", "").equals("{}")) {
                problems.add("The request has a body, and the document says that it takes none.");
            }
            return;
        }
        if (nothing) {
            if (body.path("required").booleanValue(false)) {
                problems.add("The request has no body, and the document says that it needs one.");
            }
            return;
        }
        checkJson(
                "The request body",
                body.path("content").path(JSON).get("schema"),
                JSON,
                sent,
                problems);
    }

    private void checkJson(
            String what, JsonNode schema, String contentType, String text, List<String> problems) {
        if (schema == null) {
            problems.add(what + " is JSON, and the document has no schema for it.");
            return;
        }
        if (!JSON.equals(withoutParameters(contentType))) {
            problems.add("%s is %s and not JSON.".formatted(what, contentType));
            return;
        }
        JsonNode value;
        try {
            value = json.readTree(text);
        } catch (JacksonException e) {
            value = null;
        }
        if (value == null || value.isMissingNode()) {
            // Text that cannot be read, or none at all.
            problems.add(what + " is not JSON.");
            return;
        }
        for (String problem : schemas.problems(schema, value)) {
            problems.add("%s does not fit the document. %s".formatted(what, problem));
        }
    }

    private static String withoutParameters(String contentType) {
        if (contentType == null) {
            return null;
        }
        int parameters = contentType.indexOf(';');
        String type = parameters < 0 ? contentType : contentType.substring(0, parameters);
        return type.strip().toLowerCase(Locale.ROOT);
    }
}
