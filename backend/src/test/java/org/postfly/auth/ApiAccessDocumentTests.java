package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.bodyOf;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.openapi.ServedDocument;
import org.postfly.openapi.ServedDocument.Operation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the OpenAPI document says about who gets in, held against what the API does: every operation
 * of the document is asked in every way that there is, with and without a session, a CSRF token and
 * an API key, and has to answer as the document says.
 */
@IntegrationTest
class ApiAccessDocumentTests {

    private static final String SESSION = "session";
    private static final String CSRF_TOKEN = "csrfToken";
    private static final String API_KEY = "apiKey";

    private static final String SOME_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void documentNamesTheThreeThingsThatARequestCanShow() {
        JsonNode schemes = document().get("components").get("securitySchemes");

        assertThat(schemes.propertyNames()).containsExactly(SESSION, CSRF_TOKEN, API_KEY);
        assertThat(withoutDescription(schemes.get(SESSION)))
                .isEqualTo("{\"type\":\"apiKey\",\"name\":\"postfly_session\",\"in\":\"cookie\"}");
        assertThat(withoutDescription(schemes.get(CSRF_TOKEN)))
                .isEqualTo("{\"type\":\"apiKey\",\"name\":\"X-XSRF-TOKEN\",\"in\":\"header\"}");
        assertThat(withoutDescription(schemes.get(API_KEY)))
                .isEqualTo("{\"type\":\"http\",\"scheme\":\"bearer\"}");
        for (JsonNode scheme : schemes) {
            assertThat(scheme.get("description").stringValue()).endsWith(".");
        }
    }

    @Test
    void everyOperationSaysWhoGetsInAndNothingSaysItForAll() {
        JsonNode document = document();

        assertThat(document.has("security")).isFalse();
        for (Operation operation : ServedDocument.operationsOf(document)) {
            assertThat(operation.says().has("security"))
                    .as("the ways in of %s", operation.line())
                    .isTrue();
        }
    }

    @Test
    void everyOperationLetsInWhoTheDocumentSaysAndNobodyElse() {
        List<Operation> operations = ServedDocument.operationsOf(document());
        int asked = 0;
        for (Operation operation : operations) {
            for (Set<String> shown : everyWayOfAsking()) {
                // A new instance for each request: one of them signs out.
                data.deleteEverything();
                Cookie session = TestAdmin.setUp(mvc);
                String key = TestAdmin.createKey(mvc, session);

                MvcTestResult result = ask(operation, shown, session, key);

                assertThat(outcomeOf(result))
                        .as("%s, asked with %s", operation.line(), shown)
                        .isEqualTo(expected(operation, shown));
                asked++;
            }
        }
        assertThat(asked).isEqualTo(operations.size() * 8).isGreaterThan(250);
    }

    @Test
    void operationsThatAnyoneCanAskAreTheOnesThatLeadToASignIn() {
        Set<String> open = new TreeSet<>();
        Set<String> forUsersOnly = new TreeSet<>();
        for (Operation operation : ServedDocument.operationsOf(document())) {
            List<Set<String>> ways = waysIn(operation);
            if (ways.isEmpty() || ways.stream().noneMatch(way -> way.contains(SESSION))) {
                open.add(operation.line());
            } else if (ways.stream().noneMatch(way -> way.contains(API_KEY))) {
                forUsersOnly.add(operation.line());
            }
        }

        assertThat(open)
                .containsExactly(
                        "GET /api/auth/session",
                        "POST /api/auth/login",
                        "POST /api/auth/logout",
                        "POST /api/auth/setup");
        assertThat(forUsersOnly)
                .as("a key cannot manage keys")
                .containsExactly(
                        "DELETE /api/api-keys/{id}", "GET /api/api-keys", "POST /api/api-keys");
    }

    private JsonNode document() {
        Cookie session = TestAdmin.setUp(mvc);
        JsonNode document = ServedDocument.read(mvc, session);
        data.deleteEverything();
        return document;
    }

    private static String withoutDescription(JsonNode scheme) {
        ObjectNode copy = (ObjectNode) scheme.deepCopy();
        copy.remove("description");
        return copy.toString();
    }

    /** Every set of the three things that a request can show, from none of them to all. */
    private static List<Set<String>> everyWayOfAsking() {
        List<Set<String>> ways = new ArrayList<>();
        for (int bits = 0; bits < 8; bits++) {
            Set<String> shown = new TreeSet<>();
            if ((bits & 1) != 0) {
                shown.add(SESSION);
            }
            if ((bits & 2) != 0) {
                shown.add(CSRF_TOKEN);
            }
            if ((bits & 4) != 0) {
                shown.add(API_KEY);
            }
            ways.add(shown);
        }
        return ways;
    }

    private MvcTestResult ask(Operation operation, Set<String> shown, Cookie session, String key) {
        HttpMethod method = HttpMethod.valueOf(operation.method());
        MockMvcTester.MockMvcRequestBuilder request =
                mvc.method(method).uri(operation.path().replace("{id}", SOME_ID));
        if (!method.equals(HttpMethod.GET) && !method.equals(HttpMethod.DELETE)) {
            request = request.contentType(MediaType.APPLICATION_JSON).content("{}");
        }
        if (shown.contains(SESSION)) {
            request = request.cookie(session);
        }
        if (shown.contains(CSRF_TOKEN)) {
            request = TestAdmin.withCsrfToken(request);
        }
        if (shown.contains(API_KEY)) {
            request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key);
        }
        return request.exchange();
    }

    /** Whether the request got in, and if not, the code of the answer that turned it away. */
    private static String outcomeOf(MvcTestResult result) {
        int status = result.getResponse().getStatus();
        if (status != 401 && status != 403) {
            return "in";
        }
        return status + " " + bodyOf(result).get("error").get("code").stringValue();
    }

    /**
     * What the document says about a request that shows these things.
     *
     * <p>A way in is a set of things that a request has to show all of. A request with a key is
     * answered by its key alone, so what else it shows counts for nothing.
     */
    private static String expected(Operation operation, Set<String> shown) {
        List<Set<String>> ways = waysIn(operation);
        if (ways.isEmpty()) {
            return "in";
        }
        if (shown.contains(API_KEY)) {
            return ways.contains(Set.of(API_KEY)) ? "in" : "403 forbidden";
        }
        boolean takesAToken =
                ways.stream()
                        .filter(way -> !way.contains(API_KEY))
                        .allMatch(way -> way.contains(CSRF_TOKEN));
        if (takesAToken && !shown.contains(CSRF_TOKEN)) {
            return "403 csrf_token_invalid";
        }
        return ways.stream().anyMatch(shown::containsAll) ? "in" : "401 unauthenticated";
    }

    private static List<Set<String>> waysIn(Operation operation) {
        List<Set<String>> ways = new ArrayList<>();
        for (JsonNode way : operation.says().get("security")) {
            ways.add(new TreeSet<>(way.propertyNames()));
        }
        return ways;
    }
}
