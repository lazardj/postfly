package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertError;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.events.Event;
import org.postfly.openapi.ServedDocument;
import org.postfly.openapi.ServedDocument.Operation;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/**
 * That no URL of the API takes a query parameter which the OpenAPI document does not name for it.
 * Every operation of the document is asked, so a new one needs no test of its own for this.
 */
@IntegrationTest
class ApiParametersTests {

    private static final String SOME_ID = "0193a6b2-7c1e-7000-8000-000000000001";
    private static final String NO_PARAMETERS = "This URL takes no parameters.";
    private static final String NOT_TAKEN =
            "The request has a parameter that this URL does not take. It takes: %s.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    private Cookie session;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // Every operation of the document

    @Test
    void everyOperationRefusesAParameterThatTheDocumentDoesNotNameForIt() {
        List<Operation> operations = operations();

        for (Operation operation : operations) {
            Set<String> named = operation.queryParameters();

            MvcTestResult result = ask(operation, "?zz=1");

            assertThat(result).as(operation.line()).hasStatus(HttpStatus.BAD_REQUEST);
            assertRefused(
                    result,
                    "zz",
                    named.isEmpty()
                            ? NO_PARAMETERS
                            : NOT_TAKEN.formatted(String.join(", ", named)));
        }
        assertThat(operations).hasSizeGreaterThan(30);
        assertThat(TestAdmin.signedIn(mvc.get().uri("/api/sources"), session))
                .as("none of them was done: the one that signs out neither")
                .hasStatusOk();
    }

    /** With a parameter of another operation, which a URL could take for its own by mistake. */
    @ParameterizedTest
    @ValueSource(strings = {"source", "limit", "q", "id", "connectionIds", "destinationId"})
    void everyOperationRefusesTheParametersOfTheOthers(String name) {
        int refused = 0;
        for (Operation operation : operations()) {
            if (operation.queryParameters().contains(name)) {
                continue;
            }

            MvcTestResult result = ask(operation, "?" + name + "=" + SOME_ID);

            assertThat(result).as(operation.line()).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(bodyOf(result).get("error").get("details").get("field").asString())
                    .as(operation.line())
                    .isEqualTo(name);
            refused++;
        }
        assertThat(refused).isGreaterThan(29);
    }

    @Test
    void everyParameterThatTheDocumentNamesIsOneThatItsUrlTakes() {
        int asked = 0;
        for (Operation operation : operations()) {
            for (String name : operation.queryParameters()) {
                MvcTestResult result = ask(operation, "?" + name + "=x");

                assertThat(textOf(result))
                        .as("%s with %s", operation.line(), name)
                        .doesNotContain("does not take")
                        .doesNotContain(NO_PARAMETERS);
                asked++;
            }
        }
        // Seven of the list of events, two of the list of connections and two of the activity.
        assertThat(asked).isEqualTo(11);
    }

    // Nothing is done for a request that is refused

    /**
     * The request that showed what was missing: the connections of a replay belong in its body. In
     * the query string they were passed over, and the event went through every connection.
     */
    @Test
    void replayWithItsConnectionsInTheQueryStringIsRefusedAndReplaysNothing() {
        Source source = data.source("orders");
        Destination billing = data.destination("https://billing.test/hooks");
        Destination audit = data.destination("https://audit.test/hooks");
        Connection toBilling = data.connection(source, billing);
        data.connection(source, audit);
        Event event = data.event(source);
        String replay = "/api/events/" + event.getId() + "/replay";

        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.post().uri(replay + "?connectionIds=" + toBilling.getId()),
                                session)
                        .exchange();

        assertRefused(result, "connectionIds", NO_PARAMETERS);
        assertThat(deliveries()).isZero();
        assertThat(TestAdmin.signedIn(mvc.post().uri(replay), session))
                .as("without the parameter, the replay goes through both")
                .hasStatusOk();
        assertThat(deliveries()).isEqualTo(2);
    }

    @Test
    void deletionWithAParameterDeletesNothing() {
        Source source = data.source("orders");
        String url = "/api/sources/" + source.getId();

        assertRefused(
                TestAdmin.signedIn(mvc.delete().uri(url + "?force=true"), session).exchange(),
                "force",
                NO_PARAMETERS);

        assertThat(TestAdmin.signedIn(mvc.get().uri(url), session)).hasStatusOk();
    }

    @Test
    void changeWithAParameterChangesNothing() {
        Source source = data.source("orders");
        Destination destination = data.destination("https://billing.test/hooks");
        String ofTheSource = "/api/sources/" + source.getId();
        String ofTheDestination = "/api/destinations/" + destination.getId();

        assertRefused(
                TestAdmin.signedIn(mvc.patch().uri(ofTheSource + "?dryRun=true"), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Renamed\"}")
                        .exchange(),
                "dryRun",
                NO_PARAMETERS);
        assertRefused(
                TestAdmin.signedIn(mvc.post().uri(ofTheDestination + "/pause?minutes=5"), session)
                        .exchange(),
                "minutes",
                NO_PARAMETERS);

        assertThat(got(ofTheSource).get("name").asString()).isEqualTo(source.getName());
        assertThat(got(ofTheDestination).get("paused").asBoolean()).isFalse();
    }

    @Test
    void newThingWithAParameterIsNotCreated() {
        assertRefused(
                TestAdmin.signedIn(mvc.post().uri("/api/api-keys?name=ci"), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"ci\"}")
                        .exchange(),
                "name",
                NO_PARAMETERS);
        assertRefused(
                TestAdmin.signedIn(mvc.post().uri("/api/sources?verifier=none"), session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Orders\", \"verifier\": \"none\"}")
                        .exchange(),
                "verifier",
                NO_PARAMETERS);

        assertThat(jdbc.sql("SELECT count(*) FROM api_keys").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM sources").query(Long.class).single()).isZero();
    }

    @Test
    void signOutWithAParameterSignsNobodyOut() {
        assertRefused(
                TestAdmin.signedIn(mvc.post().uri("/api/auth/logout?everywhere=true"), session)
                        .exchange(),
                "everywhere",
                NO_PARAMETERS);

        assertThat(TestAdmin.signedIn(mvc.get().uri("/api/sources"), session)).hasStatusOk();
    }

    // Who is asked

    /** Whoever is not signed in learns nothing of the API, also not what a URL takes. */
    @Test
    void requestOfNobodyIsToldToSignInFirst() {
        assertError(
                mvc.get().uri("/api/sources?zz=1").exchange(),
                HttpStatus.UNAUTHORIZED,
                "unauthenticated",
                "Sign in to use the API.");
    }

    @Test
    void urlThatIsOpenToAnyoneRefusesAParameterFromAnyone() {
        assertRefused(mvc.get().uri("/api/auth/session?zz=1").exchange(), "zz", NO_PARAMETERS);
        assertThat(mvc.get().uri("/api/auth/session")).hasStatusOk();
    }

    @Test
    void requestWithAKeyIsAnsweredLikeOneOfTheAdmin() {
        String key = TestAdmin.createKey(mvc, session);

        assertRefused(
                mvc.get()
                        .uri("/api/stats?zz=1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange(),
                "zz",
                NO_PARAMETERS);
        assertRefused(
                mvc.get()
                        .uri("/api/events?zz=1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange(),
                "zz",
                NOT_TAKEN.formatted("cursor, from, limit, q, source, state, to"));
    }

    // What is not in the document

    @ParameterizedTest
    @ValueSource(strings = {"/api/openapi.json", "/api/openapi.json.yaml"})
    void documentItselfTakesNoParameters(String url) {
        assertThat(TestAdmin.signedIn(mvc.get().uri(url), session)).hasStatusOk();

        assertRefused(
                TestAdmin.signedIn(mvc.get().uri(url + "?zz=1"), session).exchange(),
                "zz",
                NO_PARAMETERS);
    }

    /** No handler is asked, so the answer is the one that there is nothing, as it was. */
    @Test
    void urlWithoutAHandlerAnswersAsItDidWithoutAParameter() {
        assertError(
                TestAdmin.signedIn(mvc.get().uri("/api/nothing-is-here?zz=1"), session).exchange(),
                HttpStatus.NOT_FOUND,
                "not_found",
                "The API has nothing at this URL.");
        assertError(
                TestAdmin.signedIn(mvc.put().uri("/api/sources?zz=1"), session).exchange(),
                HttpStatus.METHOD_NOT_ALLOWED,
                "method_not_allowed",
                "This URL does not take requests with this method.");
    }

    // The query string

    @ParameterizedTest
    @ValueSource(strings = {"", "?", "?&", "?&&&"})
    void queryStringWithoutAParameterIsNone(String query) {
        assertThat(TestAdmin.signedIn(mvc.get().uri(URI.create("/api/stats" + query)), session))
                .hasStatusOk();
    }

    @ParameterizedTest
    @CsvSource({
        "?x, x",
        "?x=, x",
        "?x=1&x=2, x",
        "?b=1&a=2, a",
        "?_csrf=" + TestAdmin.CSRF_TOKEN + ", _csrf",
        // A name that is not plain is not repeated.
        "?%3Cscript%3E=1,",
        "?n%C3%A4me=1,",
        "?a+b=1,",
        "?x%5B%5D=1,",
    })
    void parameterIsRefusedWhateverItIsCalledAndWhateverItHolds(String query, String field) {
        assertRefused(
                TestAdmin.signedIn(mvc.get().uri(URI.create("/api/stats" + query)), session)
                        .exchange(),
                field,
                NO_PARAMETERS);
    }

    private List<Operation> operations() {
        return ServedDocument.operationsOf(ServedDocument.read(mvc, session));
    }

    /** The operation as the admin asks for it, with a body where one can be. */
    private MvcTestResult ask(Operation operation, String query) {
        HttpMethod method = HttpMethod.valueOf(operation.method());
        MockMvcTester.MockMvcRequestBuilder request =
                TestAdmin.signedIn(
                        mvc.method(method).uri(operation.path().replace("{id}", SOME_ID) + query),
                        session);
        if (!method.equals(HttpMethod.GET) && !method.equals(HttpMethod.DELETE)) {
            request = request.contentType(MediaType.APPLICATION_JSON).content("{}");
        }
        return request.exchange();
    }

    private JsonNode got(String url) {
        MvcTestResult result = TestAdmin.signedIn(mvc.get().uri(url), session).exchange();
        assertThat(result).hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    private long deliveries() {
        return jdbc.sql("SELECT count(*) FROM deliveries").query(Long.class).single();
    }
}
