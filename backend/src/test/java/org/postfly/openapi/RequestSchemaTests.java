package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.openapi.ServedDocument.Operation;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the OpenAPI document says that a request takes, held against what the API takes.
 *
 * <p>For every operation with a body, the test starts from a body that has every field and sends
 * what the schema of the body says about each of them: the field as {@code null}, left out, as a
 * value of another kind, as a word that is none of its words, at its limits and one past them, and
 * next to a field that the schema does not have. The API has to take what the schema takes and
 * refuse what it does not.
 *
 * <p>The other direction, an answer that the document does not describe, is checked for every
 * request of every test ({@link DocumentCheckConfiguration}).
 */
@IntegrationTest
class RequestSchemaTests {

    private static final String SCHEMAS = "#/components/schemas/";

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private Cookie session;
    private int count;

    /** The operations with a body, by their id, and what a request to each one is sent with. */
    private final Map<String, Supplier<Prepared>> operations = new LinkedHashMap<>();

    RequestSchemaTests() {
        operations.put("setup", this::setup);
        operations.put("login", this::login);
        operations.put("createApiKey", this::createApiKey);
        operations.put("createSource", this::createSource);
        operations.put("changeSource", this::changeSource);
        operations.put("createDestination", this::createDestination);
        operations.put("changeDestination", this::changeDestination);
        operations.put("createConnection", this::createConnection);
        operations.put("changeConnection", this::changeConnection);
        operations.put("replayEvent", this::replayEvent);
        operations.put("retryFailedDeliveries", this::retryFailedDeliveries);
    }

    /**
     * @param url where the request goes
     * @param cookie the cookie of the admin's session, or {@code null} for a request of nobody
     * @param full a body that the operation takes and that has every field of its schema, down to
     *     the fields of what is inside
     */
    private record Prepared(String url, Cookie cookie, ObjectNode full) {}

    /**
     * One request to send.
     *
     * @param what what is special about it, for the message of a failure
     * @param body makes the body out of a full one. {@code null} is a request without a body.
     * @param taken whether the schema takes the body
     */
    private record Variant(String what, Function<ObjectNode, JsonNode> body, boolean taken) {}

    @BeforeEach
    @AfterEach
    void cleanUp() {
        startOver();
    }

    @Test
    void everyOperationWithABodyIsTried() {
        Set<String> withABody = new TreeSet<>();
        for (Operation operation : ServedDocument.operationsOf(document())) {
            if (operation.says().has("requestBody")) {
                withABody.add(operation.id());
            }
        }

        assertThat(new TreeSet<>(operations.keySet())).isEqualTo(withABody);
    }

    @Test
    void apiTakesWhatTheSchemaOfABodyTakesAndRefusesTheRest() {
        JsonNode document = document();
        List<String> problems = new ArrayList<>();
        Map<String, Integer> sent = new LinkedHashMap<>();

        for (Map.Entry<String, Supplier<Prepared>> entry : operations.entrySet()) {
            Operation operation = ServedDocument.operation(document, entry.getKey());
            startOver();
            Walk walk = new Walk(document, operation, entry.getValue().get().full());

            assertThat(walk.tried)
                    .as("the fields of %s that the full body of this test has", operation.id())
                    .isEqualTo(walk.declared);
            for (Variant variant : walk.variants) {
                if (!usesTheSameAdminAgain(operation)) {
                    startOver();
                }
                Prepared prepared = entry.getValue().get();
                String outcome = send(operation, prepared, variant.body().apply(prepared.full()));
                String expected = variant.taken() ? "" + walk.success : "400";
                if (!outcome.equals(expected)) {
                    problems.add(
                            "%s, %s: the document says %s, the API answered %s"
                                    .formatted(operation.id(), variant.what(), expected, outcome));
                }
            }
            sent.put(operation.id(), walk.variants.size());
        }

        assertThat(problems).isEmpty();
        // A walk that found nothing to try would agree with any API.
        assertThat(sent)
                .containsEntry("setup", 14)
                .containsEntry("createApiKey", 10)
                .containsEntry("replayEvent", 13);
        assertThat(sent.get("createSource")).isGreaterThan(30);
        assertThat(sent.get("createDestination")).isGreaterThan(35);
        assertThat(sent.get("createConnection")).isGreaterThan(70);
    }

    /** The setup and a sign-in each need an instance of their own: one creates the admin. */
    private static boolean usesTheSameAdminAgain(Operation operation) {
        return !operation.path().startsWith("/api/auth/");
    }

    private Prepared setup() {
        return new Prepared("/api/auth/setup", null, emailAndPassword());
    }

    private Prepared login() {
        admin();
        return new Prepared("/api/auth/login", null, emailAndPassword());
    }

    private ObjectNode emailAndPassword() {
        return object(
                "{\"email\": \"%s\", \"password\": \"%s\"}"
                        .formatted(TestAdmin.EMAIL, TestAdmin.PASSWORD));
    }

    private Prepared createApiKey() {
        return new Prepared("/api/api-keys", admin(), object("{\"name\": \"deploy script\"}"));
    }

    private Prepared createSource() {
        return new Prepared("/api/sources", admin(), sourceWithEveryField());
    }

    private Prepared changeSource() {
        Source source = data.source("orders-" + ++count);
        return new Prepared("/api/sources/" + source.getId(), admin(), sourceWithEveryField());
    }

    /**
     * With the verifier that needs nothing, so that the source is also one without the other
     * fields.
     */
    private ObjectNode sourceWithEveryField() {
        return object(
                """
                {"slug": "shop-orders-%d", "name": "Shop orders", "verifier": "none",
                 "verifierConfig": {}, "secret": "shop-signing-secret-0001",
                 "dedupeMode": "header", "dedupeHeader": "X-Shop-Delivery", "enabled": false}
                """
                        .formatted(++count));
    }

    private Prepared createDestination() {
        return new Prepared("/api/destinations", admin(), destinationWithEveryField());
    }

    private Prepared changeDestination() {
        Destination destination = data.destination();
        return new Prepared(
                "/api/destinations/" + destination.getId(), admin(), destinationWithEveryField());
    }

    private ObjectNode destinationWithEveryField() {
        return object(
                """
                {"name": "Billing", "url": "https://billing.test/hooks?team=a",
                 "headers": {"Authorization": "Bearer a-token-of-the-tests", "X-Env": "production"},
                 "signingSecret": "a-signing-secret-of-the-tests", "timeoutMs": 2500,
                 "maxConcurrency": 3, "paused": true}
                """);
    }

    private Prepared createConnection() {
        Source source = data.source("orders-" + ++count);
        Destination destination = data.destination();
        ObjectNode full = connectionWithEveryField();
        full.put("sourceId", source.getId().toString());
        full.put("destinationId", destination.getId().toString());
        return new Prepared("/api/connections", admin(), full);
    }

    private Prepared changeConnection() {
        Connection connection =
                data.connection(data.source("orders-" + ++count), data.destination());
        return new Prepared(
                "/api/connections/" + connection.getId(), admin(), connectionWithEveryField());
    }

    /** With every field that a change takes. A new connection has two more. */
    private ObjectNode connectionWithEveryField() {
        return object(
                """
                {"name": "Orders to billing",
                 "filterRules": [{"path": "$.type", "op": "eq", "value": "invoice.paid"},
                                 {"header": "X-Shop-Topic", "op": "in", "value": ["orders"]}],
                 "retryPolicy": {"maxAttempts": 5, "schedule": ["10s", "2m"], "jitter": 0.5,
                                 "retryOn4xx": true},
                 "enabled": false}
                """);
    }

    private Prepared replayEvent() {
        Source source = data.source("orders-" + ++count);
        Connection connection = data.connection(source, data.destination());
        return new Prepared(
                "/api/events/" + data.event(source).getId() + "/replay",
                admin(),
                object("{\"connectionIds\": [\"%s\"]}".formatted(connection.getId())));
    }

    private Prepared retryFailedDeliveries() {
        return new Prepared(
                "/api/deliveries/bulk-retry",
                admin(),
                object(
                        """
                        {"destinationId": "%s", "from": "2026-01-01T00:00:00Z",
                         "to": "2026-02-01T00:00:00Z"}
                        """
                                .formatted(data.destination().getId())));
    }

    private void startOver() {
        data.deleteEverything();
        session = null;
    }

    /** The cookie of the admin, who is created when there is none. */
    private Cookie admin() {
        if (session == null) {
            session = TestAdmin.setUp(mvc);
        }
        return session;
    }

    private JsonNode document() {
        JsonNode document = ServedDocument.read(mvc, admin());
        startOver();
        return document;
    }

    private ObjectNode object(String text) {
        return (ObjectNode) json.readTree(text);
    }

    /**
     * @param body the body, or {@code null} for a request without one
     * @return the status of the answer, or what the check of every request has against it
     */
    private String send(Operation operation, Prepared prepared, JsonNode body) {
        MockMvcTester.MockMvcRequestBuilder request =
                TestAdmin.withCsrfToken(
                        mvc.method(HttpMethod.valueOf(operation.method())).uri(prepared.url()));
        if (prepared.cookie() != null) {
            request = request.cookie(prepared.cookie());
        }
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body.toString());
        }
        try {
            MvcTestResult result = request.exchange();
            return "" + result.getResponse().getStatus();
        } catch (AssertionError disagreement) {
            // The check of every request: the API took what the document does not describe.
            return "something that the document does not have (" + disagreement.getMessage() + ")";
        }
    }

    /**
     * Goes through the schema of a body and a full body side by side, and collects what there is to
     * send.
     */
    private final class Walk {

        private final JsonNode document;
        private final JsonNode root;
        private final Set<String> needed;

        /** The status of an answer to a request that was taken. */
        final int success;

        final List<Variant> variants = new ArrayList<>();

        /** Every place of the schema that can have a value, such as {@code retryPolicy.jitter}. */
        final Set<String> declared = new TreeSet<>();

        /** The places that the full body has a value at. */
        final Set<String> tried = new TreeSet<>();

        Walk(JsonNode document, Operation operation, ObjectNode full) {
            this.document = document;
            JsonNode body = operation.says().get("requestBody");
            this.root = resolved(body.get("content").get("application/json").get("schema"));
            this.needed = namesIn(root.path("required"));
            this.success = successOf(operation);

            variants.add(new Variant("every field", whole -> whole, true));
            variants.add(new Variant("only what is needed", whole -> only(whole, List.of()), true));
            variants.add(new Variant("a list", whole -> json.createArrayNode(), false));
            variants.add(new Variant("a text", whole -> json.readTree("\"text\""), false));
            variants.add(new Variant("no body", whole -> null, !body.path("required").asBoolean()));
            declare(root, "");
            inside(root, List.of(), "", full);
        }

        private static int successOf(Operation operation) {
            List<Integer> statuses = new ArrayList<>();
            for (String status : operation.says().get("responses").propertyNames()) {
                if (status.startsWith("2")) {
                    statuses.add(Integer.valueOf(status));
                }
            }
            assertThat(statuses).as("the success of %s", operation.id()).hasSize(1);
            return statuses.get(0);
        }

        /** Notes every place of a schema, whether the full body has a value there or not. */
        private void declare(JsonNode schema, String place) {
            for (Map.Entry<String, JsonNode> field : schema.path("properties").properties()) {
                declared.add(place + "." + field.getKey());
                declare(resolved(field.getValue()), place + "." + field.getKey());
            }
            JsonNode others = schema.path("additionalProperties");
            if (others.isObject()) {
                declared.add(place + ".*");
                declare(resolved(others), place + ".*");
            }
            if (schema.has("items")) {
                declared.add(place + "[]");
                declare(resolved(schema.get("items")), place + "[]");
            }
        }

        /** What there is to send about the values inside an object or a list. */
        private void inside(JsonNode schema, List<Object> path, String place, JsonNode sample) {
            JsonNode others = schema.path("additionalProperties");
            if (sample.isObject() && others.isBoolean() && !others.booleanValue()) {
                variants.add(
                        new Variant(
                                "a field that " + nameOf(path) + " does not have",
                                whole -> withAnotherField(whole, path),
                                false));
            }
            if (sample.isObject()) {
                Set<String> neededHere = namesIn(schema.path("required"));
                for (Map.Entry<String, JsonNode> field : sample.properties()) {
                    String name = field.getKey();
                    JsonNode declaredAs = schema.path("properties").get(name);
                    if (declaredAs != null) {
                        value(
                                declaredAs,
                                and(path, name),
                                place + "." + name,
                                field.getValue(),
                                neededHere.contains(name));
                    } else if (others.isObject()) {
                        value(others, and(path, name), place + ".*", field.getValue(), false);
                    }
                }
            }
            if (sample.isArray() && schema.has("items")) {
                for (int i = 0; i < sample.size(); i++) {
                    value(schema.get("items"), and(path, i), place + "[]", sample.get(i), false);
                }
            }
        }

        /** What there is to send about one value. */
        private void value(
                JsonNode declaredAs,
                List<Object> path,
                String place,
                JsonNode sample,
                boolean neededHere) {
            tried.add(place);
            JsonNode schema = resolved(declaredAs);
            if (schema.isEmpty()) {
                // It takes anything.
                return;
            }
            String name = nameOf(path);
            set(name + " as null", path, "null", takesNull(declaredAs));
            if (neededHere) {
                variants.add(new Variant("without " + name, whole -> without(whole, path), false));
            }
            for (String wrong : valuesOfAnotherKind(typeOf(schema))) {
                set(name + " as " + wrong, path, wrong, false);
            }
            if (schema.has("enum")) {
                set(name + " as a word that is none of its words", path, "\"no-such-word\"", false);
            }
            switch (schema.path("format").stringValue("")) {
                case "uuid" ->
                        set(name + " as a text that is no id", path, "\"no-such-id\"", false);
                case "date-time" -> set(name + " as no time", path, "\"last Friday\"", false);
                default -> {}
            }
            if (schema.has("minimum")) {
                long least = schema.get("minimum").longValue();
                set(name + " as its least", path, "" + least, true);
                set(name + " as one less than its least", path, "" + (least - 1), false);
            }
            if (schema.has("maximum")) {
                long most = schema.get("maximum").longValue();
                set(name + " as its most", path, "" + most, true);
                set(name + " as one more than its most", path, "" + (most + 1), false);
            }
            inside(schema, path, place, sample);
        }

        private void set(String what, List<Object> path, String value, boolean taken) {
            variants.add(
                    new Variant(what, whole -> with(whole, path, json.readTree(value)), taken));
        }

        private static List<String> valuesOfAnotherKind(String type) {
            return switch (type) {
                case "string" -> List.of("5", "true");
                case "integer" -> List.of("\"5\"", "1.5", "true");
                case "number" -> List.of("\"0.5\"", "true");
                case "boolean" -> List.of("\"true\"", "1");
                case "object" -> List.of("\"text\"", "[]");
                case "array" -> List.of("\"text\"", "{}");
                default -> throw new IllegalArgumentException("A type without a rule: " + type);
            };
        }

        /**
         * The body with what is needed and with the one field that the path begins with. So that a
         * request is refused for what the test did to the field and for nothing else: what goes
         * with one field does not have to go with another.
         */
        private ObjectNode only(ObjectNode whole, List<Object> path) {
            ObjectNode body = json.createObjectNode();
            for (String name : needed) {
                body.set(name, whole.get(name).deepCopy());
            }
            if (!path.isEmpty()) {
                String first = (String) path.get(0);
                body.set(first, whole.get(first).deepCopy());
            }
            return body;
        }

        private ObjectNode with(ObjectNode whole, List<Object> path, JsonNode value) {
            ObjectNode body = only(whole, path);
            JsonNode parent = at(body, path.subList(0, path.size() - 1));
            Object last = path.get(path.size() - 1);
            if (last instanceof Integer index) {
                ((ArrayNode) parent).set(index, value);
            } else {
                ((ObjectNode) parent).set((String) last, value);
            }
            return body;
        }

        private ObjectNode without(ObjectNode whole, List<Object> path) {
            ObjectNode body = only(whole, path);
            ObjectNode parent = (ObjectNode) at(body, path.subList(0, path.size() - 1));
            parent.remove((String) path.get(path.size() - 1));
            return body;
        }

        private ObjectNode withAnotherField(ObjectNode whole, List<Object> path) {
            ObjectNode body = only(whole, path);
            ((ObjectNode) at(body, path)).put("fieldThatNothingHas", 1);
            return body;
        }

        private static JsonNode at(JsonNode body, List<Object> path) {
            JsonNode node = body;
            for (Object step : path) {
                node = step instanceof Integer index ? node.get(index) : node.get((String) step);
            }
            return node;
        }

        private static List<Object> and(List<Object> path, Object step) {
            List<Object> longer = new ArrayList<>(path);
            longer.add(step);
            return longer;
        }

        private static String nameOf(List<Object> path) {
            if (path.isEmpty()) {
                return "the body";
            }
            StringBuilder name = new StringBuilder();
            for (Object step : path) {
                if (step instanceof Integer index) {
                    name.append('[').append(index).append(']');
                } else {
                    name.append(name.isEmpty() ? "" : ".").append(step);
                }
            }
            return name.toString();
        }

        /** The schema that says what a value is like: the named one, and without the null. */
        private JsonNode resolved(JsonNode schema) {
            JsonNode found = schema;
            for (JsonNode alternative : schema.path("oneOf")) {
                if (!isNull(alternative)) {
                    found = alternative;
                }
            }
            while (found.has("$ref")) {
                String reference = found.get("$ref").stringValue();
                assertThat(reference).startsWith(SCHEMAS);
                found =
                        document.get("components")
                                .get("schemas")
                                .get(reference.substring(SCHEMAS.length()));
            }
            return found;
        }

        private boolean takesNull(JsonNode schema) {
            for (JsonNode alternative : schema.path("oneOf")) {
                if (isNull(alternative)) {
                    return true;
                }
            }
            return namesIn(resolved(schema).path("type")).contains("null");
        }

        private static boolean isNull(JsonNode schema) {
            return schema.path("type").stringValue("").equals("null");
        }

        /** The one type of a value that is not {@code null}. */
        private static String typeOf(JsonNode schema) {
            Set<String> types = namesIn(schema.path("type"));
            types.remove("null");
            assertThat(types).as("the types of %s", schema).hasSize(1);
            return types.iterator().next();
        }

        /** The texts of a list, or the one text of a value that is a text. */
        private static Set<String> namesIn(JsonNode node) {
            Set<String> names = new TreeSet<>();
            if (node.isString()) {
                names.add(node.stringValue());
            }
            node.forEach(entry -> names.add(entry.stringValue()));
            return names;
        }
    }
}
