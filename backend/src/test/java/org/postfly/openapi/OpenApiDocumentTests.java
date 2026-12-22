package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.TestAdmin.signedIn;
import static org.postfly.TestAdmin.withCsrfToken;

import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.ApiGuide;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.openapi.ServedDocument.Operation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The OpenAPI document as the application serves it: who gets it, that it has every operation of
 * the API and nothing else, and that it says what the rules of {@link DocumentRules} promise.
 *
 * <p>That the document is right about what the API answers is not checked here. Every test that
 * sends a request to the API checks that ({@link DocumentCheckConfiguration}).
 */
@IntegrationTest
class OpenApiDocumentTests {

    private static final String YAML_URL = ServedDocument.URL + ".yaml";

    /** The body that each operation takes, by the id of the operation. All others take none. */
    private static final Map<String, String> BODIES =
            Map.ofEntries(
                    Map.entry("createApiKey", "NewKey"),
                    Map.entry("setup", "EmailAndPassword"),
                    Map.entry("login", "EmailAndPassword"),
                    Map.entry("createSource", "NewSource"),
                    Map.entry("changeSource", "SourceChange"),
                    Map.entry("createDestination", "NewDestination"),
                    Map.entry("changeDestination", "DestinationChange"),
                    Map.entry("createConnection", "NewConnection"),
                    Map.entry("changeConnection", "ConnectionChange"),
                    Map.entry("replayEvent", "Replay"),
                    Map.entry("retryFailedDeliveries", "BulkRetry"));

    /** The one body that can be left out: a replay without one goes through every connection. */
    private static final Set<String> BODIES_THAT_CAN_BE_LEFT_OUT = Set.of("replayEvent");

    /**
     * The one schema of an answer that has fields which can be left out: the rules are answered as
     * they were given.
     */
    private static final String GIVEN_BACK_AS_IT_WAS = "FilterRule";

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired private List<ApiSchemas> declared;

    @Autowired private DocumentCheckConfiguration.Checker checker;

    private Cookie session;
    private JsonNode document;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        document = ServedDocument.read(mvc, session);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // Who gets it

    @Test
    void signedInUserGetsTheDocumentAsJson() {
        MvcTestResult result = signedIn(mvc.get().uri(ServedDocument.URL), session).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(bodyOf(result).get("openapi").stringValue()).startsWith("3.1.");
    }

    @Test
    void apiKeyGetsTheDocument() {
        String key = TestAdmin.createKey(mvc, session);

        MvcTestResult result =
                mvc.get()
                        .uri(ServedDocument.URL)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(bodyOf(result)).isEqualTo(document);
    }

    @ParameterizedTest
    @ValueSource(strings = {ServedDocument.URL, YAML_URL})
    void nobodyGetsTheDocumentWithoutASignIn(String url) {
        MvcTestResult result = withCsrfToken(mvc.get().uri(url)).exchange();

        assertError(result, HttpStatus.UNAUTHORIZED, "unauthenticated", "Sign in to use the API.");
        assertThat(textOf(result)).doesNotContain("openapi");
    }

    @Test
    void documentCanBeHadAsYamlAndSaysTheSame() throws IOException {
        MvcTestResult result = signedIn(mvc.get().uri(YAML_URL), session).exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(YAMLMapper.builder().build().readTree(textOf(result))).isEqualTo(document);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/v3/api-docs",
                "/v3/api-docs.yaml",
                "/v3/api-docs/swagger-config",
                "/swagger-ui.html",
                "/swagger-ui/index.html",
                "/api/openapi",
                "/api/openapi.json/sources",
                "/api/v3/api-docs"
            })
    void documentIsNowhereElse(String url) {
        // Where springdoc puts it by itself, everyone could read it.
        MvcTestResult result = signedIn(mvc.get().uri(url), session).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(textOf(result)).doesNotContain("openapi").doesNotContain("swagger");
    }

    // What it says about itself

    @Test
    void documentNamesTheApiAndTheVersionOfTheBuild() throws IOException {
        // The version of the pom, which a release replaces with that of its tag.
        Matcher version =
                Pattern.compile("<revision>([^<]+)</revision>")
                        .matcher(Files.readString(Path.of("pom.xml")));
        assertThat(version.find()).as("the version in pom.xml").isTrue();

        assertThat(document.get("info").get("title").stringValue()).isEqualTo("Postfly API");
        assertThat(document.get("info").get("version").stringValue()).isEqualTo(version.group(1));
    }

    @Test
    void documentNamesTheLicenseOfPostfly() throws IOException {
        Matcher license =
                Pattern.compile("<license>\\s*<name>([^<]+)</name>")
                        .matcher(Files.readString(Path.of("pom.xml")));
        assertThat(license.find()).as("the license in pom.xml").isTrue();

        JsonNode said = document.get("info").get("license");
        assertThat(said.propertyNames()).containsExactly("name", "identifier");
        assertThat(said.get("name").stringValue()).isEqualTo(license.group(1));
        // As the SPDX list names the license, for a program that reads the document.
        assertThat(said.get("identifier").stringValue()).isEqualTo("Apache-2.0");
    }

    @Test
    void apiIsAtTheAddressThatTheDocumentComesFrom() {
        // And not at the address of whoever asked for the document first.
        String otherAddress = "https://postfly.elsewhere.test:8443" + ServedDocument.URL;
        MvcTestResult elsewhere = signedIn(mvc.get().uri(otherAddress), session).exchange();

        assertThat(document.get("servers").toString()).isEqualTo("[{\"url\":\"/\"}]");
        assertThat(bodyOf(elsewhere)).isEqualTo(document);
    }

    // What is in it

    @Test
    void documentHasEveryOperationOfTheApiAndNothingElse() {
        assertThat(lines(ServedDocument.operationsOf(document)))
                .isEqualTo(new TreeSet<>(handlers().keySet()))
                .hasSizeGreaterThan(30);
        assertThat(document.get("paths").propertyNames())
                .as("nothing but the admin API: not the URLs that take webhooks")
                .allMatch(path -> path.startsWith("/api/"));
    }

    @Test
    void operationHasTheNameOfItsHandlerAndNoOtherOperationHasIt() {
        Map<String, String> handlers = handlers();
        List<String> ids = new ArrayList<>();
        for (Operation operation : ServedDocument.operationsOf(document)) {
            assertThat(operation.id())
                    .as("the id of %s", operation.line())
                    .isEqualTo(handlers.get(operation.line()));
            ids.add(operation.id());
        }

        // Where two handlers have one name, springdoc tells them apart by a number that depends
        // on which of them Spring found first.
        assertThat(ids).doesNotHaveDuplicates().allMatch(id -> id.matches("[a-z][A-Za-z]+"));
    }

    @Test
    void operationIsFiledUnderThePartOfTheApiThatItsUrlNames() {
        for (Operation operation : ServedDocument.operationsOf(document)) {
            String part = operation.path().substring("/api/".length()).split("/")[0];

            assertThat(operation.says().get("tags").toString())
                    .as("the tags of %s", operation.line())
                    .isEqualTo("[\"" + part + "\"]");
        }
        assertThat(document.has("tags"))
                .as("no list of the tags, which would be in the order Spring found them in")
                .isFalse();
    }

    @Test
    void operationHasOneSuccessAndTheErrorThatEveryOperationHas() {
        for (Operation operation : ServedDocument.operationsOf(document)) {
            JsonNode responses = operation.says().get("responses");
            List<String> statuses = new ArrayList<>(responses.propertyNames());

            assertThat(statuses)
                    .as("the answers of %s", operation.line())
                    .hasSize(2)
                    .contains("default")
                    .anyMatch(status -> status.matches("20[014]"));
            assertThat(responses.get("default").get("content").toString())
                    .as("the error of %s", operation.line())
                    .isEqualTo(
                            "{\"application/json\":{\"schema\":"
                                    + "{\"$ref\":\"#/components/schemas/ApiError\"}}}");
        }
    }

    @Test
    void operationTakesTheBodyThatIsDeclaredForItOrNone() {
        Map<String, String> bodies = new TreeMap<>();
        Set<String> canBeLeftOut = new TreeSet<>();
        for (Operation operation : ServedDocument.operationsOf(document)) {
            JsonNode body = operation.says().get("requestBody");
            if (body == null) {
                continue;
            }
            assertThat(body.get("content").propertyNames())
                    .as("the body of %s", operation.id())
                    .containsExactly("application/json");
            bodies.put(operation.id(), operation.bodySchema());
            if (!body.path("required").booleanValue(false)) {
                canBeLeftOut.add(operation.id());
            }
        }

        assertThat(bodies).isEqualTo(new TreeMap<>(BODIES));
        assertThat(canBeLeftOut).isEqualTo(BODIES_THAT_CAN_BE_LEFT_OUT);
    }

    @Test
    void bodyOfAnEventIsAnsweredAsBytes() {
        Operation body = ServedDocument.operation(document, "getEventBody");

        assertThat(body.says().get("responses").get("200").get("content").toString())
                .isEqualTo(
                        "{\"application/octet-stream\":{\"schema\":"
                                + "{\"type\":\"string\",\"format\":\"binary\"}}}");
    }

    @Test
    void everyOtherSuccessWithABodyIsJsonWithASchemaOfItsOwnName() {
        for (Operation operation : ServedDocument.operationsOf(document)) {
            if (operation.id().equals("getEventBody")) {
                continue;
            }
            for (Map.Entry<String, JsonNode> response :
                    operation.says().get("responses").properties()) {
                JsonNode content = response.getValue().get("content");
                if (response.getKey().equals("204")) {
                    assertThat(content).as("204 of %s", operation.id()).isNull();
                    continue;
                }
                assertThat(content.propertyNames())
                        .as("the answer %s of %s", response.getKey(), operation.id())
                        .containsExactly("application/json");
                assertThat(content.get("application/json").get("schema").propertyNames())
                        .as("the schema of the answer %s of %s", response.getKey(), operation.id())
                        .containsExactly("$ref");
            }
        }
    }

    /**
     * The lists that can be narrowed, and the activity, which counts a period that a request
     * chooses. Which parameters those are is checked next to the controllers, which know what they
     * take (see {@code EventListTests}, {@code ConnectionEndpointTests} and {@code
     * ActivityEndpointTests}).
     */
    @Test
    void onlyTheListsThatCanBeNarrowedAndTheActivityTakeQueryParameters() {
        Set<String> taking = new TreeSet<>();
        for (Operation operation : ServedDocument.operationsOf(document)) {
            if (!operation.queryParameters().isEmpty()) {
                taking.add(operation.id());
            }
        }

        assertThat(taking).containsExactly("getActivity", "listConnections", "listEvents");
    }

    @Test
    void everyOtherParameterIsTheIdInThePath() {
        for (Operation operation : ServedDocument.operationsOf(document)) {
            List<String> inThePath = new ArrayList<>();
            for (JsonNode parameter : operation.says().path("parameters")) {
                String in = parameter.get("in").stringValue();
                assertThat(in)
                        .as("where %s takes a parameter", operation.line())
                        .isIn("path", "query");
                if (in.equals("path")) {
                    assertThat(parameter.get("required").booleanValue()).isTrue();
                    assertThat(parameter.get("schema").toString())
                            .isEqualTo("{\"type\":\"string\",\"format\":\"uuid\"}");
                    inThePath.add(parameter.get("name").stringValue());
                }
            }

            assertThat(inThePath)
                    .as("the parameters in the path of %s", operation.line())
                    .isEqualTo(operation.path().contains("{id}") ? List.of("id") : List.of());
        }
    }

    // The schemas

    @Test
    void everySchemaIsUsedAndEveryNameThatIsUsedIsThere() {
        Set<String> there =
                new TreeSet<>(document.get("components").get("schemas").propertyNames());

        // From the operations, and from there through the schemas that those name.
        Set<String> used = ServedDocument.namedIn(document.get("paths"));
        Set<String> toFollow = new TreeSet<>(used);
        while (!toFollow.isEmpty()) {
            String name = toFollow.iterator().next();
            toFollow.remove(name);
            JsonNode schema = document.get("components").get("schemas").get(name);
            assertThat(schema).as("the schema %s, which something points at", name).isNotNull();
            for (String next : ServedDocument.namedIn(schema)) {
                if (used.add(next)) {
                    toFollow.add(next);
                }
            }
        }

        assertThat(there).isEqualTo(used);
    }

    @Test
    void noSchemaStandsForAnyJson() {
        JsonNode schemas = document.get("components").get("schemas");

        assertThat(schemas.has("JsonNode")).isFalse();
        for (Map.Entry<String, JsonNode> schema : schemas.properties()) {
            assertThat(schema.getValue().isEmpty())
                    .as("the schema %s says something", schema.getKey())
                    .isFalse();
        }
        assertThat(document.toString()).doesNotContain("JsonNode");
    }

    @Test
    void answerAlwaysHasAllOfItsFields() {
        Set<String> declaredNames = declaredNames();
        JsonNode schemas = document.get("components").get("schemas");
        int fromClasses = 0;
        for (Map.Entry<String, JsonNode> schema : schemas.properties()) {
            if (declaredNames.contains(schema.getKey())) {
                continue;
            }
            fromClasses++;
            assertThat(new TreeSet<>(requiredOf(schema.getValue())))
                    .as("the fields that %s always has", schema.getKey())
                    .isEqualTo(new TreeSet<>(schema.getValue().get("properties").propertyNames()))
                    .isNotEmpty();
        }
        assertThat(fromClasses).as("schemas that springdoc made from a class").isGreaterThan(20);

        // What an answer is made of, down to the last schema, has all of its fields as well.
        Set<String> answered = new TreeSet<>();
        for (Operation operation : ServedDocument.operationsOf(document)) {
            answered.addAll(ServedDocument.namedIn(operation.says().get("responses")));
        }
        Set<String> toFollow = new TreeSet<>(answered);
        while (!toFollow.isEmpty()) {
            String name = toFollow.iterator().next();
            toFollow.remove(name);
            for (String next : ServedDocument.namedIn(schemas.get(name))) {
                if (answered.add(next)) {
                    toFollow.add(next);
                }
            }
        }
        answered.remove(GIVEN_BACK_AS_IT_WAS);
        for (String name : answered) {
            JsonNode schema = schemas.get(name);
            if (schema.has("properties")) {
                assertThat(new TreeSet<>(requiredOf(schema)))
                        .as("the fields that %s always has", name)
                        .isEqualTo(new TreeSet<>(schema.get("properties").propertyNames()));
            }
        }
    }

    @Test
    void fieldThatPointsAtASchemaSaysNothingElse() {
        for (Map.Entry<String, JsonNode> schema :
                document.get("components").get("schemas").properties()) {
            for (Map.Entry<String, JsonNode> field :
                    schema.getValue().path("properties").properties()) {
                if (field.getValue().has("$ref")) {
                    assertThat(field.getValue().propertyNames())
                            .as("%s.%s", schema.getKey(), field.getKey())
                            .containsExactly("$ref");
                }
            }
        }
    }

    /**
     * The fields whose value no class stands for. Each one points at the schema that is declared
     * for it. A field that lost that would say "a text" or "any JSON", which is true of every value
     * that it has, so that no answer and no request would show the loss.
     */
    @Test
    void fieldWithAValueThatNoClassStandsForPointsAtItsDeclaredSchema() {
        Set<String> declaredNames = declaredNames();
        Map<String, String> pointing = new TreeMap<>();
        for (Map.Entry<String, JsonNode> schema :
                document.get("components").get("schemas").properties()) {
            for (Map.Entry<String, JsonNode> field :
                    schema.getValue().path("properties").properties()) {
                for (String name : ServedDocument.namedIn(field.getValue())) {
                    if (declaredNames.contains(name)) {
                        pointing.put(schema.getKey() + "." + field.getKey(), name);
                    }
                }
            }
        }

        Map<String, String> expected = new TreeMap<>();
        for (String source : List.of("NewSource", "SourceChange", "SourceView")) {
            expected.put(source + ".dedupeMode", "DedupeMode");
            expected.put(source + ".verifierConfig", "VerifierConfig");
        }
        expected.put("SourceWithSecretView.dedupeMode", "DedupeMode");
        expected.put("SourceWithSecretView.verifierConfig", "VerifierConfig");
        for (String connection : List.of("NewConnection", "ConnectionChange", "ConnectionView")) {
            expected.put(connection + ".filterRules", "FilterRules");
        }
        expected.put("NewConnection.retryPolicy", "NewRetryPolicy");
        expected.put("ConnectionChange.retryPolicy", "NewRetryPolicy");
        expected.put("ConnectionView.retryPolicy", "RetryPolicy");
        expected.put("DeliveryView.state", "DeliveryState");
        expected.put("DeliveryView.origin", "DeliveryOrigin");
        assertThat(pointing).isEqualTo(expected);
    }

    @Test
    void pathsAndSchemasAreInTheOrderOfTheirNames() {
        // And not in the order in which Spring found the controllers, which is another one on
        // another machine.
        List<String> paths = new ArrayList<>(document.get("paths").propertyNames());
        List<String> schemas =
                new ArrayList<>(document.get("components").get("schemas").propertyNames());

        assertThat(paths).isSorted().hasSizeGreaterThan(15);
        assertThat(schemas).isSorted().hasSizeGreaterThan(40);
    }

    @Test
    void documentIsTheSameEveryTimeItIsAskedFor() {
        String first = textOf(signedIn(mvc.get().uri(ServedDocument.URL), session).exchange());
        String inGerman =
                textOf(
                        signedIn(mvc.get().uri(ServedDocument.URL), session)
                                .header(HttpHeaders.ACCEPT_LANGUAGE, "de-DE")
                                .exchange());

        assertThat(inGerman).isEqualTo(first);
    }

    // The check that every other test makes

    @Test
    void everyRequestOfATestToTheApiIsHeldAgainstTheDocument() {
        long before = checker.checked();

        signedIn(mvc.get().uri("/api/sources"), session).exchange();
        mvc.get().uri("/api/nothing-there").exchange();
        signedIn(mvc.post().uri("/api/sources"), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .exchange();

        assertThat(checker.checked() - before).isEqualTo(3);
    }

    @Test
    void requestThatDoesNotGoToTheApiIsNotHeldAgainstTheDocument() {
        long before = checker.checked();

        mvc.post().uri("/in/no-such-source").content("{}").exchange();
        mvc.get().uri("/").exchange();

        assertThat(checker.checked()).isEqualTo(before);
    }

    @Test
    void testFailsWhenTheDocumentIsWrongAboutItsRequest() {
        // The API takes this and the document does not have it: a list that is asked with a body.
        assertThatThrownBy(() ->
                        signedIn(mvc.get().uri("/api/sources"), session)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"anything\": 1}")
                                .exchange())
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("The API and its OpenAPI document do not agree.")
                .hasMessageContaining(
                        "GET /api/sources (200): The request has a body, and the document says"
                                + " that it takes none.");
    }

    /** The same check holds every error against the table of errors in the guide to the API. */
    @Test
    void testFailsWhenItGetsAnErrorThatTheGuideDoesNotList() {
        ApiGuide withOneError =
                ApiGuide.of(
                        """

                        ## Errors

                        | `401` | `unauthenticated` | The request has no sign-in and no API key. |
                        """);
        Optional<ApiGuide> guide = checker.holdErrorsAgainst(Optional.of(withOneError));
        try {
            // The one that this guide lists.
            assertThat(mvc.get().uri("/api/sources").exchange()).hasStatus(401);
            assertThatThrownBy(() ->
                            signedIn(mvc.get().uri("/api/sources/" + UUID.randomUUID()), session)
                                    .exchange())
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("GET /api/sources/")
                    .hasMessageContaining(
                            "was answered with an error that the guide to the API lacks.")
                    .hasMessageContaining("docs/api.md does not list the error not_found (404).");
        } finally {
            checker.holdErrorsAgainst(guide);
        }
        // With the guide that there is, the same request is fine again.
        assertThat(signedIn(mvc.get().uri("/api/sources/" + UUID.randomUUID()), session).exchange())
                .hasStatus(404);
    }

    private Set<String> declaredNames() {
        Set<String> names = new TreeSet<>();
        names.add(DocumentRules.ERROR);
        declared.forEach(feature -> names.addAll(feature.schemas().keySet()));
        return names;
    }

    private static List<String> requiredOf(JsonNode schema) {
        List<String> names = new ArrayList<>();
        schema.path("required").forEach(name -> names.add(name.stringValue()));
        return names;
    }

    private static Set<String> lines(List<Operation> operations) {
        Set<String> lines = new TreeSet<>();
        operations.forEach(operation -> lines.add(operation.line()));
        return lines;
    }

    /**
     * The handlers of the API as Spring has them: the method and the path of each, and the name of
     * the Java method behind it.
     */
    private Map<String, String> handlers() {
        Map<String, String> handlers = new HashMap<>();
        mappings.getHandlerMethods()
                .forEach((mapping, handler) -> {
                    if (!handler.getBeanType().getPackageName().startsWith("org.postfly")) {
                        // The two of springdoc, which serve the document.
                        return;
                    }
                    for (String path : mapping.getPatternValues()) {
                        if (!path.startsWith("/api/")) {
                            continue;
                        }
                        for (RequestMethod method : mapping.getMethodsCondition().getMethods()) {
                            handlers.put(method + " " + path, handler.getMethod().getName());
                        }
                    }
                });
        return handlers;
    }
}
