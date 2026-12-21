package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postfly.common.ApiError;
import org.postfly.connections.Connection;
import org.postfly.events.Event;
import org.postfly.openapi.ServedDocument;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Keeps {@code docs/api.md} honest: its requests, its errors, its fields and their defaults, its
 * numbers and its examples must be the ones of the API.
 *
 * <p>The other way round, an error that the API answers and the guide does not list fails the test
 * that got it, whichever test that is (see {@link org.postfly.openapi.DocumentCheckConfiguration}).
 */
@IntegrationTest
class ApiGuideTests {

    /** The document is no request of its own document, and the guide has it all the same. */
    private static final Set<String> THE_DOCUMENT_ITSELF =
            Set.of("GET /api/openapi.json", "GET /api/openapi.json.yaml");

    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Pattern ONE_LITERAL = Pattern.compile("`([^`]+)`");

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private ApiGuide guide;
    private Cookie session;
    private JsonNode document;

    @BeforeEach
    void readTheGuideAndSetUpTheInstance() {
        assumeTrue(ApiGuide.read().isPresent(), "docs/api.md is not next to the backend folder");
        guide = ApiGuide.read().orElseThrow();
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        document = ServedDocument.read(mvc, session);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // The requests

    @Test
    void guideHasEveryRequestOfTheApiAndNoOther() {
        Set<String> ofTheApi = new TreeSet<>(THE_DOCUMENT_ITSELF);
        ServedDocument.operationsOf(document).forEach(operation -> ofTheApi.add(operation.line()));

        assertThat(guide.requests()).isEqualTo(ofTheApi);
        assertThat(ofTheApi).hasSizeGreaterThan(30);
    }

    @Test
    void documentIsWhereTheGuideSaysItIs() {
        for (String request : THE_DOCUMENT_ITSELF) {
            String url = request.substring("GET ".length());

            assertThat(admin(mvc.get().uri(url))).as(url).hasStatusOk();
            assertThat(mvc.get().uri(url).exchange()).as(url + ", for nobody").hasStatus(401);
        }
        assertThat(guide.section("## The OpenAPI document"))
                .contains("It is OpenAPI %s,".formatted(majorAndMinor(document)));
    }

    // The errors

    /**
     * Every error of the guide is one that the API gives, with the status that the guide has for
     * it. A code that this test knows no way to is one too many in the guide, or one that the test
     * has to learn.
     */
    @Test
    void everyErrorOfTheGuideIsOneThatTheApiAnswers() {
        Map<String, Supplier<MvcTestResult>> ways = waysToEveryError();
        Map<String, Integer> listed = guide.errors();

        Set<String> withAWay = new TreeSet<>(ways.keySet());
        // Nothing that a test may do makes Postfly fail.
        withAWay.add(ApiError.INTERNAL_ERROR);
        assertThat(listed.keySet()).containsExactlyInAnyOrderElementsOf(withAWay);
        assertThat(listed).containsEntry(ApiError.INTERNAL_ERROR, 500);

        ways.forEach((code, way) -> {
            MvcTestResult answer = way.get();

            assertThat(answer).as(code).hasStatus(listed.get(code));
            JsonNode error = ApiAnswers.bodyOf(answer).get("error");
            assertThat(error.get("code").asString()).isEqualTo(code);
            assertThat(error.get("message").asString()).as(code).endsWith(".");
            assertThat(error.get("details").isObject()).as(code).isTrue();
        });
    }

    private Map<String, Supplier<MvcTestResult>> waysToEveryError() {
        Map<String, Supplier<MvcTestResult>> ways = new LinkedHashMap<>();
        ways.put("invalid_input", () -> admin(mvc.get().uri("/api/events?limit=0")));
        ways.put("invalid_body", () -> admin(json(mvc.post().uri("/api/sources"), "[1, 2]")));
        ways.put("unauthenticated", () -> mvc.get().uri("/api/sources").exchange());
        ways.put("invalid_api_key", () -> withKey("pf_" + "a".repeat(43), "/api/sources"));
        ways.put("invalid_credentials", () -> signIn("another password, a wrong one"));
        ways.put(
                "csrf_token_invalid",
                () -> json(mvc.post().uri("/api/sources"), "{}").cookie(session).exchange());
        ways.put("forbidden", () -> withKey(TestAdmin.createKey(mvc, session), "/api/api-keys"));
        ways.put("not_found", () -> admin(mvc.get().uri("/api/sources/" + UUID.randomUUID())));
        ways.put("method_not_allowed", () -> admin(json(mvc.put().uri("/api/sources"), "{}")));
        ways.put(
                "not_acceptable",
                () -> admin(mvc.get().uri("/api/sources").accept(MediaType.TEXT_HTML)));
        ways.put(
                "setup_done",
                () ->
                        TestAdmin.withCsrfToken(
                                        json(
                                                mvc.post().uri("/api/auth/setup"),
                                                emailAnd(TestAdmin.PASSWORD)))
                                .exchange());
        ways.put(
                "slug_taken",
                () -> {
                    data.source("taken");
                    return admin(
                            json(mvc.post().uri("/api/sources"), source("\"slug\": \"taken\"")));
                });
        ways.put(
                "destination_in_use",
                () -> {
                    Connection connection =
                            data.connection(data.source("in-use"), data.destination());
                    return admin(
                            mvc.delete()
                                    .uri(
                                            "/api/destinations/"
                                                    + connection.getDestination().getId()));
                });
        ways.put("headers_unreadable", this::changeOfHeadersThatCannotBeRead);
        ways.put(
                "no_enabled_connection",
                () -> {
                    Event event = data.event(data.source("lonely"));
                    return admin(mvc.post().uri("/api/events/" + event.getId() + "/replay"));
                });
        ways.put("delivery_not_failed", () -> admin(retryOf(delivery("waiting"))));
        ways.put(
                "delivery_already_repeated",
                () -> {
                    UUID failed = delivery("failed");
                    jdbc.sql(
                                    "UPDATE deliveries SET state = 'FAILED', next_attempt_at = NULL"
                                            + " WHERE id = ?")
                            .param(failed)
                            .update();
                    assertThat(admin(retryOf(failed))).as("the first retry").hasStatusOk();
                    return admin(retryOf(failed));
                });
        ways.put(
                "body_too_large",
                () -> admin(json(mvc.post().uri("/api/sources"), bodyOf(1024 * 1024 + 1))));
        ways.put(
                "unsupported_media_type",
                () ->
                        admin(
                                mvc.post()
                                        .uri("/api/sources")
                                        .contentType(MediaType.TEXT_PLAIN)
                                        .content("{}")));
        // The last one: after it, nobody signs in from the address of the tests.
        ways.put(
                "too_many_sign_in_attempts",
                () -> {
                    MvcTestResult answer = signIn("a wrong password");
                    for (int more = 0;
                            more < 30 && answer.getResponse().getStatus() == 401;
                            more++) {
                        answer = signIn("a wrong password");
                    }
                    assertThat(answer.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
                    assertThat(
                                    ApiAnswers.bodyOf(answer)
                                            .at("/error/details/retryAfterSeconds")
                                            .isInt())
                            .as("what the guide says the answer has")
                            .isTrue();
                    return answer;
                });
        return ways;
    }

    private MvcTestResult changeOfHeadersThatCannotBeRead() {
        String id =
                ApiAnswers.idOf(
                        created(
                                "/api/destinations",
                                """
                                {"name": "Billing", "url": "https://billing.test/hooks",
                                 "headers": {"X-Api-Key": "a token of the tests"}}
                                """));
        jdbc.sql(
                        """
                        UPDATE destinations
                        SET headers_enc = set_byte(headers_enc, 20, get_byte(headers_enc, 20) # 1)
                        WHERE id = ?
                        """)
                .param(UUID.fromString(id))
                .update();
        return admin(
                json(
                        mvc.patch().uri("/api/destinations/" + id),
                        "{\"headers\": {\"X-Other\": \"another one\"}}"));
    }

    /** The example of an error in the guide is an answer of the API, word for word. */
    @Test
    void exampleOfAnErrorIsWhatTheApiAnswers() {
        List<String> examples = guide.codeBlocks("## Errors", "json");
        assertThat(examples).hasSize(1);

        MvcTestResult answer =
                admin(json(mvc.post().uri("/api/sources"), source("\"slug\": \"No Slug\"")));

        assertThat(answer).hasStatus(400);
        assertThat(ApiAnswers.bodyOf(answer)).isEqualTo(JSON.readTree(examples.get(0)));
    }

    // The fields

    @ParameterizedTest
    @CsvSource({
        "The fields of a source, NewSource",
        "The fields of a destination, NewDestination",
        "The fields of a connection, NewConnection",
    })
    void fieldsOfTheGuideAreTheOnesThatTheApiTakes(String heading, String schema) {
        JsonNode taken = document.at("/components/schemas/" + schema);
        Map<String, String> explained = guide.table("### " + heading);

        assertThat(explained.keySet())
                .containsExactlyInAnyOrderElementsOf(taken.get("properties").propertyNames());
        Set<String> required = new TreeSet<>();
        taken.get("required").forEach(name -> required.add(name.asString()));
        explained.forEach((field, byItself) ->
                assertThat(byItself.equals("none, required"))
                        .as("%s is required", field)
                        .isEqualTo(required.contains(field)));
    }

    /** What the guide says a field is by itself is what a new thing has that names no field. */
    @Test
    void defaultsOfTheGuideAreWhatANewThingGets() {
        JsonNode source = created("/api/sources", source("\"verifier\": \"none\""));
        JsonNode destination =
                created(
                        "/api/destinations",
                        "{\"name\": \"Billing\", \"url\": \"https://billing.test/hooks\"}");
        JsonNode connection =
                created(
                        "/api/connections",
                        "{\"sourceId\": \"%s\", \"destinationId\": \"%s\"}"
                                .formatted(ApiAnswers.idOf(source), ApiAnswers.idOf(destination)));

        int checked = 0;
        checked += holdsItsDefaults(source, "### The fields of a source");
        checked += holdsItsDefaults(destination, "### The fields of a destination");
        checked += holdsItsDefaults(connection, "### The fields of a connection");
        assertThat(checked).as("the fields with a default that the guide writes out").isEqualTo(8);
        assertThat(source.get("slug").asString()).as("a random one").hasSizeGreaterThan(15);
        assertThat(source.get("secretSet").asBoolean()).isFalse();
        assertThat(source.get("dedupeHeader").isNull()).isTrue();
        assertThat(destination.get("headerNames")).isEqualTo(JSON.readTree("[]"));
        assertThat(destination.get("signingSecretSet").asBoolean()).isFalse();
        assertThat(connection.get("name").isNull()).isTrue();
    }

    /**
     * @return how many fields of the table have a default that is written out, such as {@code
     *     `true`}. Each of them is held against the thing.
     */
    private int holdsItsDefaults(JsonNode thing, String heading) {
        int checked = 0;
        for (Map.Entry<String, String> row : guide.table(heading).entrySet()) {
            Matcher literal = ONE_LITERAL.matcher(row.getValue());
            if (!literal.matches()) {
                continue;
            }
            assertThat(thing.get(row.getKey()))
                    .as("%s of %s", row.getKey(), heading)
                    .isEqualTo(valueOf(literal.group(1)));
            checked++;
        }
        return checked;
    }

    /**
     * What a literal of the guide stands for: JSON, or a text that the guide has without quotes.
     */
    private static JsonNode valueOf(String literal) {
        try {
            return JSON.readTree(literal);
        } catch (RuntimeException e) {
            return JsonNodeFactory.instance.stringNode(literal);
        }
    }

    @Test
    void dedupeModesAndStatesOfTheGuideAreTheOnesOfTheApi() {
        assertThat(guide.table("### Dedupe modes").keySet())
                .containsExactlyInAnyOrderElementsOf(valuesOf("DedupeMode"));
        String states = guide.table("### The list").get("state");
        assertThat(states).isNotNull();
        Matcher inBackticks = ONE_LITERAL.matcher(states);
        Set<String> named = new TreeSet<>();
        while (inBackticks.find()) {
            named.add(inBackticks.group(1));
        }
        assertThat(named).containsExactlyInAnyOrderElementsOf(valuesOf("DeliveryState"));
    }

    private List<String> valuesOf(String schema) {
        return document.at("/components/schemas/" + schema + "/enum")
                .valueStream()
                .map(JsonNode::asString)
                .toList();
    }

    // The list of events

    @Test
    void parametersOfTheListOfEventsAreTheOnesOfTheGuide() {
        ServedDocument.Operation list = ServedDocument.operation(document, "listEvents");
        Set<String> explained = new TreeSet<>(guide.table("### The list").keySet());
        // These two are in the text about the pages.
        explained.addAll(Set.of("limit", "cursor"));

        assertThat(explained).isEqualTo(list.queryParameters());
        JsonNode limit = null;
        for (JsonNode parameter : list.says().get("parameters")) {
            if (parameter.get("name").asString().equals("limit")) {
                limit = parameter.get("schema");
            }
        }
        assertThat(limit).isNotNull();
        assertThat(guide.section("### The list"))
                .contains(
                        "A page has up to `limit` events: %d by itself, %d at most."
                                .formatted(
                                        limit.get("default").asInt(),
                                        limit.get("maximum").asInt()));
    }

    @Test
    void searchTakesAsManyCharactersAsTheGuideSays() {
        assertThat(guide.table("### The list").get("q")).endsWith("Up to 500 characters.");

        assertThat(admin(mvc.get().uri("/api/events?q={q}", "a".repeat(500)))).hasStatusOk();
        assertThat(admin(mvc.get().uri("/api/events?q={q}", "a".repeat(501)))).hasStatus(400);
    }

    @Test
    void exampleOfACursorIsOne() {
        List<String> examples = guide.codeBlocks("### The list", "json");
        assertThat(examples).hasSize(1);
        JsonNode page = JSON.readTree(examples.get(0));

        MvcTestResult next =
                admin(mvc.get().uri("/api/events?cursor={c}", page.get("nextCursor").asString()));

        assertThat(next).hasStatusOk();
        assertThat(ApiAnswers.bodyOf(next).propertyNames())
                .containsExactlyElementsOf(page.propertyNames());
        assertThat(admin(mvc.get().uri("/api/events?cursor=no-cursor"))).hasStatus(400);
    }

    // The activity

    /** The parameters, the periods and the defaults of the guide are those of the document. */
    @Test
    void parametersOfTheActivityAreTheOnesOfTheGuide() {
        ServedDocument.Operation activity = ServedDocument.operation(document, "getActivity");
        Map<String, String> explained = guide.table("### The activity");

        assertThat(explained.keySet()).isEqualTo(activity.queryParameters());
        for (JsonNode parameter : activity.says().get("parameters")) {
            String name = parameter.get("name").asString();
            JsonNode schema = parameter.get("schema");
            assertThat(explained.get(name))
                    .as(name)
                    .endsWith("`%s` by itself.".formatted(schema.get("default").asString()));
            if (schema.has("enum")) {
                List<String> values = new ArrayList<>();
                schema.get("enum").forEach(value -> values.add("`" + value.asString() + "`"));
                assertThat(explained.get(name))
                        .as(name)
                        .startsWith(
                                String.join(", ", values.subList(0, values.size() - 1))
                                        + " or "
                                        + values.getLast()
                                        + ":");
            }
        }
    }

    // The numbers

    @Test
    void bodyOfTheSizeThatTheGuideHasIsReadAndALargerOneIsNot() {
        assertThat(guide.section("## Requests"))
                .contains("A body of more than 1 MiB is answered with `413`.");

        MvcTestResult read = admin(json(mvc.post().uri("/api/sources"), bodyOf(1024 * 1024)));

        // It is read, and then it is refused for its name, which is too long.
        ApiAnswers.assertRefused(read, "name", "The name can have up to 100 characters.");
        assertThat(guide.meanings("### The fields of a source").get("name"))
                .contains("Up to 100 characters");
    }

    @Test
    void slugHasTheLengthsThatTheGuideSays() {
        assertThat(guide.meanings("### The fields of a source").get("slug"))
                .contains("3 to 64 lowercase letters, digits and hyphens");

        for (int length : List.of(3, 64)) {
            String slug = "a".repeat(length);
            assertThat(admin(json(mvc.post().uri("/api/sources"), source(slugged(slug)))))
                    .as("a slug of %d characters", length)
                    .hasStatus(201);
        }
        for (String slug : List.of("ab", "a".repeat(65), "Shop", "a_b")) {
            assertThat(admin(json(mvc.post().uri("/api/sources"), source(slugged(slug)))))
                    .as(slug)
                    .hasStatus(400);
        }
    }

    @Test
    void secretShowsItsEndAsTheGuideSays() {
        assertThat(guide.section("### The fields of a source"))
                .contains("`secretHint` has its last 4 characters")
                .contains("A secret of fewer than 16\n  characters shows nothing.");

        JsonNode shown = created("/api/sources", source("\"secret\": \"0123456789abcdef\""));
        JsonNode hidden = created("/api/sources", source("\"secret\": \"0123456789abcde\""));

        assertThat(shown.get("secretHint").asString()).isEqualTo("cdef");
        assertThat(hidden.get("secretSet").asBoolean()).isTrue();
        assertThat(hidden.get("secretHint").isNull()).isTrue();
    }

    @Test
    void limitsOfADestinationAreTheOnesOfTheGuide() {
        Map<String, String> fields = guide.meanings("### The fields of a destination");
        JsonNode schema = document.at("/components/schemas/NewDestination/properties");

        for (String field : List.of("timeoutMs", "maxConcurrency")) {
            assertThat(fields.get(field))
                    .contains(
                            "`%d` to `%d`"
                                    .formatted(
                                            schema.get(field).get("minimum").asInt(),
                                            schema.get(field).get("maximum").asInt()));
        }
    }

    // Requests

    private MvcTestResult admin(MockMvcTester.MockMvcRequestBuilder request) {
        return TestAdmin.signedIn(request, session).exchange();
    }

    private JsonNode created(String url, String body) {
        MvcTestResult result = admin(json(mvc.post().uri(url), body));
        assertThat(result).as(url).hasStatus(201);
        return ApiAnswers.bodyOf(result);
    }

    private MvcTestResult withKey(String key, String url) {
        return mvc.get().uri(url).header(HttpHeaders.AUTHORIZATION, "Bearer " + key).exchange();
    }

    private MvcTestResult signIn(String password) {
        return TestAdmin.withCsrfToken(json(mvc.post().uri("/api/auth/login"), emailAnd(password)))
                .exchange();
    }

    private static MockMvcTester.MockMvcRequestBuilder json(
            MockMvcTester.MockMvcRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private MockMvcTester.MockMvcRequestBuilder retryOf(UUID delivery) {
        return mvc.post().uri("/api/deliveries/" + delivery + "/retry");
    }

    /** A pending delivery of a new event, through a new connection of a new source. */
    private UUID delivery(String slug) {
        Source source = data.source(slug);
        Connection connection = data.connection(source, data.destination());
        return data.delivery(data.event(source), connection).getId();
    }

    private static String emailAnd(String password) {
        return "{\"email\": \"%s\", \"password\": \"%s\"}".formatted(TestAdmin.EMAIL, password);
    }

    /**
     * The body of a new source that checks nothing, with one more field or a field in its place.
     */
    private static String source(String field) {
        return field.startsWith("\"verifier\"")
                ? "{\"name\": \"Shop\", %s}".formatted(field)
                : "{\"name\": \"Shop\", \"verifier\": \"none\", %s}".formatted(field);
    }

    private static String slugged(String slug) {
        return "\"slug\": \"%s\"".formatted(slug);
    }

    /** The body of a new source that has this many bytes, by the length of its name. */
    private static String bodyOf(int bytes) {
        String around = "{\"name\": \"\", \"verifier\": \"none\"}";
        return around.replace("\"\"", "\"" + "a".repeat(bytes - around.length()) + "\"");
    }

    private static String majorAndMinor(JsonNode document) {
        String version = document.get("openapi").asString();
        return version.substring(0, version.lastIndexOf('.'));
    }
}
