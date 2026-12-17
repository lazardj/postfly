package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.ApiAnswers;
import org.postfly.IntegrationTest;
import org.postfly.RawHttp;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API keys of the instance, over HTTP: creating, listing and revoking them. How a key lets a
 * request in is the subject of {@link ApiKeyAuthenticationTests}. These tests commit their rows and
 * clean up afterwards.
 */
@IntegrationTest
class ApiKeyEndpointTests {

    private static final String NAME_ONLY =
            "The request has a field that this URL does not take. It takes: name.";

    private static final String UNAUTHENTICATED =
            """
            {"error": {"code": "unauthenticated", "message": "Sign in to use the API.",
                       "details": {}}}
            """;
    private static final String FORBIDDEN_WITH_A_KEY =
            """
            {"error": {"code": "forbidden", "details": {},
                       "message": "An API key cannot do this. It takes a user who is signed in."}}
            """;

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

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

    // Creating a key

    @Test
    void creatingAKeyAnswersWithTheKey() throws Exception {
        MvcTestResult result = create("{\"name\": \"ci\"}");

        assertThat(result)
                .hasStatus(HttpStatus.CREATED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode created = bodyOf(result);
        String key = created.get("key").asString();
        assertThat(created.propertyNames())
                .containsExactly(
                        "id", "name", "prefix", "key", "createdAt", "lastUsedAt", "revokedAt");
        assertThat(key).matches("pf_[A-Za-z0-9]{43}");
        assertThat(created.get("name").asString()).isEqualTo("ci");
        assertThat(created.get("prefix").asString()).isEqualTo(key.substring(0, 11));
        assertThat(created.get("lastUsedAt").isNull()).isTrue();
        assertThat(created.get("revokedAt").isNull()).isTrue();

        Map<String, Object> row = onlyRow();
        assertThat(row)
                .containsEntry("id", UUID.fromString(created.get("id").asString()))
                .containsEntry("name", "ci")
                .containsEntry("key_hash", ApiKeySecret.hash(key))
                .containsEntry(
                        "created_at",
                        Timestamp.from(Instant.parse(created.get("createdAt").asString())));
        assertThat(
                        jdbc.sql("SELECT email FROM users WHERE id = ?")
                                .param(row.get("created_by"))
                                .query(String.class)
                                .single())
                .as("the key says who created it")
                .isEqualTo(TestAdmin.EMAIL);
    }

    /** The key is in this answer and nowhere else, so nothing on the way may keep a copy. */
    @Test
    void answerWithTheKeyIsNotKeptByABrowserOrAProxy() {
        MvcTestResult result = create("{\"name\": \"ci\"}");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    @Test
    void nameIsStoredWithoutTheSpacesAroundItAndAnsweredThatWay() throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"  deploys of bo  \"}"));

        assertThat(created.get("name").asString()).isEqualTo("deploys of bo");
        assertThat(onlyRow()).containsEntry("name", "deploys of bo");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"name\": null}",
                "{\"name\": \"\"}",
                "{\"name\": \"   \"}",
                "{\"name\": \"two\\nlines\"}",
            })
    void nameThatCannotBeUsedIsRefusedAsInputOfThatField(String body) {
        assertThat(create(body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error")
                .asMap()
                .containsEntry("code", "invalid_input")
                .containsEntry("details", Map.of("field", "name"));
        assertThat(rows()).isZero();
    }

    @Test
    void nameOfMoreThanAHundredCharactersIsRefused() {
        assertThat(create("{\"name\": \"%s\"}".formatted("x".repeat(101))))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.message")
                .isEqualTo("The name can have up to 100 characters.");
        assertThat(create("{\"name\": \"%s\"}".formatted("x".repeat(100))))
                .hasStatus(HttpStatus.CREATED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ci", "[]", "{\"name\": "})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        assertThat(create(body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(rows()).isZero();
    }

    /** Jackson alone would read the number as its digits and name the key "5". */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"name\": 5}",
                "{\"name\": 1.5}",
                "{\"name\": true}",
                "{\"name\": [\"ci\"]}",
                "{\"name\": {\"is\": \"ci\"}}",
            })
    void valueOfAnotherKindIsNotTakenForTheName(String body) {
        assertThat(create(body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(rows()).isZero();
    }

    /** A key that was asked to end on a day would be created as one that never ends. */
    @ParameterizedTest
    @ValueSource(strings = {"expiresAt", "scopes", "Name", "description"})
    void fieldThatANewKeyDoesNotTakeIsRefusedAndNamed(String field) {
        MvcTestResult result =
                create("{\"name\": \"ci\", \"%s\": \"2027-01-01T00:00:00Z\"}".formatted(field));

        ApiAnswers.assertRefused(result, field, NAME_ONLY);
        assertThat(rows()).isZero();
    }

    /** A list that looks narrowed would be taken for one that was. */
    @ParameterizedTest
    @CsvSource({"?revoked=false, revoked", "?limit=1, limit", "?name=ci&x=1, name", "?x, x"})
    void listTakesNoParametersAndRefusesOne(String query, String named) {
        assertThat(create("{\"name\": \"ci\"}")).hasStatus(HttpStatus.CREATED);

        MvcTestResult result = mvc.get().uri("/api/api-keys" + query).cookie(session).exchange();

        ApiAnswers.assertRefused(result, named, "This URL takes no parameters.");
    }

    /** A record prints its fields, and what is printed can end up in a log. */
    @Test
    void textOfTheAnswerWithTheKeyDoesNotShowTheKey() {
        String key = "pf_" + "aB3".repeat(14) + "z";
        ApiKeyController.CreatedKeyView view =
                new ApiKeyController.CreatedKeyView(
                        UUID.randomUUID(), "ci", "pf_aB3aB3aB", key, Instant.now(), null, null);

        assertThat(view.toString())
                .contains("ci")
                .contains("pf_aB3aB3aB")
                .doesNotContain(key)
                .doesNotContain(key.substring(11));
    }

    /**
     * The key is made by Postfly, and so is everything else about it. A request that sends one of
     * these in its place is refused, and not answered as if it had been taken.
     */
    @ParameterizedTest
    @ValueSource(strings = {"key", "prefix", "keyHash", "id", "revokedAt", "createdBy"})
    void whoeverCreatesAKeyCannotChooseWhatPostflyMakes(String field) {
        String wanted = "pf_" + "aB3".repeat(14) + "z";

        MvcTestResult result =
                create("{\"name\": \"ci\", \"%s\": \"%s\"}".formatted(field, wanted));

        ApiAnswers.assertRefused(result, field, NAME_ONLY);
        assertThat(ApiAnswers.textOf(result)).doesNotContain(wanted);
        assertThat(rows()).isZero();
    }

    @Test
    void creatingAKeyNeedsTheCsrfToken() {
        MvcTestResult result =
                mvc.post()
                        .uri("/api/api-keys")
                        .cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"ci\"}")
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(rows()).isZero();
    }

    // The list

    @Test
    void listOfNoKeysIsEmpty() {
        assertThat(list()).hasStatusOk().bodyJson().isStrictlyEqualTo("{\"items\": []}");
    }

    /** The key is shown when it is created and never again, and its hash is shown never. */
    @Test
    void listShowsAKeyWithoutTheKeyAndWithoutItsHash() throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"ci\"}"));
        String key = created.get("key").asString();

        MvcTestResult result = list();

        assertThat(result).hasStatusOk();
        JsonNode body = bodyOf(result);
        assertThat(body.propertyNames()).containsExactly("items");
        assertThat(body.get("items").size()).isEqualTo(1);
        JsonNode listed = body.get("items").get(0);
        assertThat(listed.propertyNames())
                .containsExactly("id", "name", "prefix", "createdAt", "lastUsedAt", "revokedAt");
        for (String same : new String[] {"id", "name", "prefix", "createdAt"}) {
            assertThat(listed.get(same)).as(same).isEqualTo(created.get(same));
        }
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(key)
                .doesNotContain(key.substring(11))
                .doesNotContain(ApiKeySecret.hash(key));
    }

    @Test
    void keysAreListedNewestFirst() throws Exception {
        String first = bodyOf(create("{\"name\": \"first\"}")).get("id").asString();
        String second = bodyOf(create("{\"name\": \"second\"}")).get("id").asString();
        String third = bodyOf(create("{\"name\": \"third\"}")).get("id").asString();

        assertThat(list())
                .bodyJson()
                .extractingPath("$.items[*].id")
                .asArray()
                .containsExactly(third, second, first);
    }

    @Test
    void listSaysWhenAKeyWasLastUsed() throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"ci\"}"));
        Instant before = Instant.now().minusSeconds(1);

        mvc.get()
                .uri("/api/auth/session")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + created.get("key").asString())
                .exchange();

        JsonNode listed = bodyOf(list()).get("items").get(0);
        assertThat(Instant.parse(listed.get("lastUsedAt").asString()))
                .isBetween(before, Instant.now().plusSeconds(1));
    }

    // Revoking a key

    @Test
    void revokedKeyStaysInTheListAndSaysSinceWhen() throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"ci\"}"));
        Instant before = Instant.now().minusSeconds(1);

        MvcTestResult result = revoke(created.get("id").asString());

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(result.getResponse().getContentAsString()).isEmpty();
        JsonNode listed = bodyOf(list()).get("items").get(0);
        assertThat(listed.get("id")).isEqualTo(created.get("id"));
        assertThat(Instant.parse(listed.get("revokedAt").asString()))
                .isBetween(before, Instant.now().plusSeconds(1));
    }

    @Test
    void revokedKeyLetsNobodyInFromTheNextRequestOn() throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"ci\"}"));
        String key = created.get("key").asString();
        assertThat(withKey(HttpMethod.GET, "/api/does-not-exist", key))
                .as("the key lets its holder in, who learns that the API has no such URL")
                .hasStatus(HttpStatus.NOT_FOUND);

        revoke(created.get("id").asString());

        assertThat(withKey(HttpMethod.GET, "/api/does-not-exist", key))
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
    }

    @Test
    void revokingAKeyTwiceIsFineAndKeepsTheTimeOfTheFirst() throws Exception {
        String id = bodyOf(create("{\"name\": \"ci\"}")).get("id").asString();
        revoke(id);
        Object firstTime = onlyRow().get("revoked_at");

        MvcTestResult again = revoke(id);

        assertThat(again).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(onlyRow()).containsEntry("revoked_at", firstTime);
    }

    @Test
    void revokingOneKeyLeavesTheOthersInUse() throws Exception {
        JsonNode revoked = bodyOf(create("{\"name\": \"ci\"}"));
        JsonNode kept = bodyOf(create("{\"name\": \"deploys\"}"));

        revoke(revoked.get("id").asString());

        assertThat(withKey(HttpMethod.GET, "/api/does-not-exist", kept.get("key").asString()))
                .hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void thereIsNothingToRevokeUnderAnIdThatNoKeyHas() throws Exception {
        bodyOf(create("{\"name\": \"ci\"}"));

        assertThat(revoke("0193a6b2-7c1e-7000-8000-000000000001"))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {"code": "not_found", "details": {},
                                   "message": "There is no API key with this id."}}
                        """);
        assertThat(onlyRow()).containsEntry("revoked_at", null);
    }

    /** An id that can be no id is the id of nothing, and no fault of Postfly. */
    @ParameterizedTest
    @ValueSource(strings = {"1", "not-an-id", "0193a6b2-7c1e-7000-8000", "null"})
    void textThatIsNoIdNamesNoKey(String id) throws Exception {
        bodyOf(create("{\"name\": \"ci\"}"));

        assertThat(revoke(id))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("not_found");
        assertThat(onlyRow()).containsEntry("revoked_at", null);
    }

    @Test
    void revokingAKeyNeedsTheCsrfToken() throws Exception {
        String id = bodyOf(create("{\"name\": \"ci\"}")).get("id").asString();

        MvcTestResult result = mvc.delete().uri("/api/api-keys/" + id).cookie(session).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(onlyRow()).containsEntry("revoked_at", null);
    }

    /** A key is created and revoked, and that is all: it has nothing that can be changed. */
    @ParameterizedTest
    @CsvSource({
        "DELETE, /api/api-keys",
        "PUT, /api/api-keys",
        "PATCH, /api/api-keys",
        "GET, /api/api-keys/%s",
        "PUT, /api/api-keys/%s",
        "PATCH, /api/api-keys/%s",
        "POST, /api/api-keys/%s",
    })
    void otherMethodsAreNotTaken(String method, String uri) throws Exception {
        String id = bodyOf(create("{\"name\": \"ci\"}")).get("id").asString();

        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method)).uri(uri.formatted(id)),
                                session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"other\"}")
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(onlyRow()).containsEntry("name", "ci").containsEntry("revoked_at", null);
    }

    // Who may do this

    @ParameterizedTest
    @CsvSource({
        "GET, /api/api-keys",
        "POST, /api/api-keys",
        "DELETE, /api/api-keys/%s",
        "GET, /api/api-keys/",
        "GET, /api/api-keys/%s/more",
    })
    void nobodyGetsHereWithoutASignIn(String method, String uri) throws Exception {
        String id = bodyOf(create("{\"name\": \"ci\"}")).get("id").asString();

        MvcTestResult result =
                TestAdmin.withCsrfToken(
                                mvc.method(HttpMethod.valueOf(method)).uri(uri.formatted(id)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"other\"}")
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .isStrictlyEqualTo(UNAUTHENTICATED);
        assertThat(rows()).isEqualTo(1);
        assertThat(onlyRow()).containsEntry("revoked_at", null);
    }

    /**
     * A key that could create keys would outlive its own revocation, in the keys that it created.
     * So a key cannot see, create or revoke keys, also not itself.
     */
    @ParameterizedTest
    @CsvSource({
        "GET, /api/api-keys",
        "POST, /api/api-keys",
        "DELETE, /api/api-keys/%s",
        "GET, /api/api-keys/",
        "GET, /api/api-keys/%s",
        "PUT, /api/api-keys/%s",
        "GET, /api/api-keys/%s/more",
        "GET, /api/api-keys/a/b/c",
    })
    void requestWithAnApiKeyDoesNotGetHere(String method, String uri) throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"ci\"}"));
        String id = created.get("id").asString();

        MvcTestResult result =
                mvc.method(HttpMethod.valueOf(method))
                        .uri(uri.formatted(id))
                        .header(
                                HttpHeaders.AUTHORIZATION,
                                "Bearer " + created.get("key").asString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"other\"}")
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .isStrictlyEqualTo(FORBIDDEN_WITH_A_KEY);
        assertThat(rows()).isEqualTo(1);
        assertThat(onlyRow()).containsEntry("revoked_at", null);
    }

    /** The cookie of the admin next to a key changes nothing: the key decides alone. */
    @Test
    void requestWithAnApiKeyDoesNotGetHereWithTheCookieOfTheAdminEither() throws Exception {
        JsonNode created = bodyOf(create("{\"name\": \"ci\"}"));

        MvcTestResult result =
                TestAdmin.signedIn(mvc.get().uri("/api/api-keys"), session)
                        .header(
                                HttpHeaders.AUTHORIZATION,
                                "Bearer " + created.get("key").asString())
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .isStrictlyEqualTo(FORBIDDEN_WITH_A_KEY);
    }

    /**
     * Each line is sent as it is, through the real server, with a key. The rule that keeps keys out
     * and the controller have to read a URL the same way, so that no spelling gets a key to the
     * list.
     */
    @ParameterizedTest
    @CsvSource({
        "/api/api-keys, 403",
        "/api/api-keys/, 403",
        "/api/api-keys?x=1, 403",
        // An encoded letter is still the letter.
        "/api/api%2Dkeys, 403",
        "/api/%61pi-keys, 403",
        "/%61pi/api-keys, 403",
        // Not the URL of the keys. The key lets its holder in, and the API has nothing there.
        "/api/api-keys.json, 404",
        "/api/Api-Keys, 404",
        "/api/api-keysx, 404",
        // Spellings that no honest client uses are refused before any rule is asked.
        "/api//api-keys, 400",
        "/api/api-keys;x=y, 400",
        "/api/x/../api-keys, 400",
        "/api%2Fapi-keys, 400",
        "/api/api-keys%2F, 400",
    })
    void noSpellingOfTheUrlGetsAKeyToTheKeys(String uri, int status) throws Exception {
        String key = bodyOf(create("{\"name\": \"ci\"}")).get("key").asString();

        RawHttp.Response response =
                RawHttp.send(
                        port,
                        RawHttp.bytes(
                                ("GET %s HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer %s"
                                                + "\r\nConnection: close\r\n\r\n")
                                        .formatted(uri, key)));

        assertThat(response.status()).isEqualTo(status);
        assertThat(response.text()).doesNotContain("\"items\"").doesNotContain("\"prefix\"");
    }

    // Helpers

    private MvcTestResult create(String body) {
        return TestAdmin.signedIn(mvc.post().uri("/api/api-keys"), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult list() {
        return mvc.get().uri("/api/api-keys").cookie(session).exchange();
    }

    private MvcTestResult revoke(String id) {
        return TestAdmin.signedIn(mvc.delete().uri("/api/api-keys/" + id), session).exchange();
    }

    private MvcTestResult withKey(HttpMethod method, String uri, String key) {
        return mvc.method(method)
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                .exchange();
    }

    private JsonNode bodyOf(MvcTestResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    private Map<String, Object> onlyRow() {
        return jdbc.sql("SELECT * FROM api_keys").query().singleRow();
    }

    private long rows() {
        return jdbc.sql("SELECT count(*) FROM api_keys").query(Long.class).single();
    }
}
