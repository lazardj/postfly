package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.sources.SourceApi.assertNotFound;
import static org.postfly.sources.SourceApi.assertRefused;
import static org.postfly.sources.SourceApi.bodyOf;
import static org.postfly.sources.SourceApi.idOf;
import static org.postfly.sources.SourceApi.textOf;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.Fixtures;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Changing a source over HTTP: a request names the fields that change, and the others stay. These
 * tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class SourceChangeTests {

    /** A source with every field set, by the hmac verifier and with a header to tell by. */
    private static final String SHOP =
            """
            {"slug": "shop", "name": "Shop", "verifier": "hmac",
             "verifierConfig": {"header": "X-Shop-Signature"},
             "secret": "shop-signing-secret-0001", "dedupeMode": "header",
             "dedupeHeader": "X-Shop-Id"}
            """;

    private static final String SHOP_SECRET = "shop-signing-secret-0001";
    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String SLUG_RULE =
            "A slug has 3 to 64 characters: lowercase letters, digits and hyphens.";
    private static final String VERIFIERS = "github, hmac, none, stripe";
    private static final String HEADER_IS_REQUIRED =
            "The hmac verifier cannot use these options: \"header\" is required.";
    private static final String NAME_THE_HEADER =
            "Name the header in dedupeHeader. With the dedupeMode header, the source tells"
                    + " webhooks apart by it.";
    private static final String HEADER_ONLY_WITH_ITS_MODE =
            "A source has a dedupeHeader only with the dedupeMode header.";

    private static final String GITHUB_SECRET = "postfly-github-fixture-secret";
    private static final byte[] GITHUB_PING = Fixtures.bytes("github/ping.json");
    // Made with OpenSSL, see GitHubVerifierTests.
    private static final String GITHUB_PING_SIGNATURE =
            "sha256=65fa9538aa0ed9b9db12ea5e545d021ce05f04c452d002603b86c060488ebb02";

    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private SecretCipher cipher;

    @Autowired private JsonMapper json;

    private Cookie session;
    private SourceApi api;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new SourceApi(mvc, session, jdbc);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // What is named changes, the rest stays

    @Test
    void changeOfTheNameLeavesEverythingElseAsItIs() {
        JsonNode created = api.created(SHOP);
        String id = idOf(created);
        Map<String, Object> before = api.row(id);

        MvcTestResult result = api.change(id, "{\"name\": \"  Shop orders \"}");

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode changed = bodyOf(result);
        assertThat(changed.propertyNames()).containsExactlyElementsOf(created.propertyNames());
        assertThat(changed.get("name").asString()).isEqualTo("Shop orders");
        for (String field : created.propertyNames()) {
            if (!field.equals("name") && !field.equals("updatedAt")) {
                assertThat(changed.get(field)).as(field).isEqualTo(created.get(field));
            }
        }
        assertThat(Instant.parse(changed.get("updatedAt").asString()))
                .isAfter(Instant.parse(created.get("updatedAt").asString()));

        Map<String, Object> after = api.row(id);
        assertThat(after).containsEntry("name", "Shop orders");
        assertThat(without(after, "name", "updated_at"))
                .as("the row, with the encrypted secret as it was")
                .isEqualTo(without(before, "name", "updated_at"));
    }

    @Test
    void changeThatNamesNothingChangesNothing() {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);
        String read = textOf(api.get(id));

        assertThat(api.change(id, "{}"))
                .hasStatus(HttpStatus.OK)
                .bodyJson()
                .isStrictlyEqualTo(read);

        assertThat(api.row(id)).isEqualTo(before);
    }

    /** Also the time of the last change stays, because there was none. */
    @Test
    void changeToWhatTheSourceAlreadyIsChangesNothing() {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        api.changed(
                id,
                """
                {"slug": "shop", "name": "Shop", "verifier": "hmac",
                 "verifierConfig": {"header": "X-Shop-Signature"}, "dedupeMode": "header",
                 "dedupeHeader": "X-Shop-Id", "enabled": true}
                """);

        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void answerToAChangeIsTheAnswerToReadingTheSourceAfterwards() {
        String id = idOf(api.created(SHOP));

        MvcTestResult changed =
                api.change(
                        id,
                        """
                        {"slug": "shop-2", "name": "Shop 2", "verifier": "stripe",
                         "verifierConfig": {"toleranceSeconds": 60},
                         "secret": "whsec_0123456789abcdef", "dedupeMode": "body_hash",
                         "enabled": false}
                        """);

        assertThat(changed).hasStatus(HttpStatus.OK);
        assertThat(api.get(id)).bodyJson().isStrictlyEqualTo(textOf(changed));
        JsonNode source = bodyOf(changed);
        assertThat(source.get("slug").asString()).isEqualTo("shop-2");
        assertThat(source.get("name").asString()).isEqualTo("Shop 2");
        assertThat(source.get("verifier").asString()).isEqualTo("stripe");
        assertThat(source.get("verifierConfig"))
                .isEqualTo(json.readTree("{\"toleranceSeconds\": 60}"));
        assertThat(source.get("secretHint").asString()).isEqualTo("cdef");
        assertThat(source.get("dedupeMode").asString()).isEqualTo("body_hash");
        assertThat(source.get("dedupeHeader").isNull()).isTrue();
        assertThat(source.get("enabled").booleanValue()).isFalse();
        assertThat(api.row(id))
                .containsEntry("slug", "shop-2")
                .containsEntry("name", "Shop 2")
                .containsEntry("verifier", "stripe")
                .containsEntry("verifier_config", "{\"toleranceSeconds\": 60}")
                .containsEntry("dedupe_mode", "body_hash")
                .containsEntry("dedupe_header", null)
                .containsEntry("enabled", false);
        assertThat(storedSecret(id)).isEqualTo("whsec_0123456789abcdef");
    }

    @Test
    void changeDoesNotMoveTheTimeTheSourceWasCreated() {
        JsonNode created = api.created(SHOP);

        JsonNode changed = api.changed(idOf(created), "{\"enabled\": false}");

        assertThat(changed.get("createdAt")).isEqualTo(created.get("createdAt"));
        assertThat(api.row(idOf(created)).get("created_at"))
                .isEqualTo(
                        java.sql.Timestamp.from(
                                Instant.parse(created.get("createdAt").asString())));
    }

    // The slug

    @Test
    void changeOfTheSlugMovesTheUrlOfTheWebhooks() {
        String id =
                idOf(
                        api.created(
                                "{\"slug\": \"old-url\", \"name\": \"a\", \"verifier\":"
                                        + " \"none\"}"));
        assertThat(api.webhook("old-url", BODY)).hasStatus(HttpStatus.OK);

        JsonNode changed = api.changed(id, "{\"slug\": \"new-url\"}");

        assertThat(changed.get("slug").asString()).isEqualTo("new-url");
        assertThat(api.webhook("old-url", BODY)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(api.webhook("new-url", BODY)).hasStatus(HttpStatus.OK);
        assertThat(api.events(id)).as("the events stay with the source").isEqualTo(2);
    }

    @Test
    void slugOfAnotherSourceIsRefusedWith409AndNothingChanges() {
        api.created("{\"slug\": \"taken\", \"name\": \"other\", \"verifier\": \"none\"}");
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        MvcTestResult result = api.change(id, "{\"slug\": \"taken\", \"name\": \"New name\"}");

        assertThat(result)
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {"code": "slug_taken", "message": "Another source has this slug.",
                                   "details": {"field": "slug"}}}
                        """);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void sourceCanBeGivenTheSlugThatItHas() {
        String id = idOf(api.created(SHOP));

        assertThat(api.changed(id, "{\"slug\": \"shop\", \"name\": \"b\"}").get("slug").asString())
                .isEqualTo("shop");
    }

    // Enabled or not

    @Test
    void disabledSourceTakesNoWebhooksUntilItIsEnabledAgain() {
        String id =
                idOf(api.created("{\"slug\": \"shop\", \"name\": \"a\", \"verifier\": \"none\"}"));

        assertThat(api.changed(id, "{\"enabled\": false}").get("enabled").booleanValue()).isFalse();
        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.NOT_FOUND);

        assertThat(api.changed(id, "{\"enabled\": true}").get("enabled").booleanValue()).isTrue();
        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.OK);
        assertThat(api.events(id)).isEqualTo(1);
    }

    // The verifier and its options

    /** The options belong to the verifier. The secret does not: two verifiers can share it. */
    @Test
    void changeToAnotherVerifierStartsWithNoOptionsAndKeepsTheSecret() {
        String id =
                idOf(
                        api.created(
                                """
                                {"slug": "github", "name": "GitHub", "verifier": "hmac",
                                 "secret": "%s", "verifierConfig":
                                 {"header": "X-Hub-Signature-256", "prefix": "sha256="}}
                                """
                                        .formatted(GITHUB_SECRET)));
        assertThat(api.webhook("github", GITHUB_PING, "X-Hub-Signature-256", GITHUB_PING_SIGNATURE))
                .hasStatus(HttpStatus.OK);
        String secretBefore = (String) api.row(id).get("secret_enc");

        JsonNode changed = api.changed(id, "{\"verifier\": \"github\"}");

        assertThat(changed.get("verifier").asString()).isEqualTo("github");
        assertThat(changed.get("verifierConfig")).isEqualTo(json.readTree("{}"));
        assertThat(changed.get("secretSet").booleanValue()).isTrue();
        assertThat(api.row(id))
                .containsEntry("verifier", "github")
                .containsEntry("verifier_config", "{}")
                .containsEntry("secret_enc", secretBefore);
        assertThat(api.webhook("github", GITHUB_PING, "X-Hub-Signature-256", GITHUB_PING_SIGNATURE))
                .hasStatus(HttpStatus.OK);
    }

    @Test
    void changeToAVerifierThatNeedsOptionsIsRefusedWithoutThem() {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        assertRefused(
                api.change(id, "{\"verifier\": \"hmac\"}"), "verifierConfig", HEADER_IS_REQUIRED);
        assertRefused(
                api.change(id, "{\"verifier\": \"hmac\", \"verifierConfig\": null}"),
                "verifierConfig",
                HEADER_IS_REQUIRED);

        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void changeToAVerifierWithItsOptionsInOneRequest() {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));

        JsonNode changed =
                api.changed(
                        id,
                        "{\"verifier\": \"hmac\", \"verifierConfig\": {\"header\":"
                                + " \"X-Signature\"}}");

        assertThat(changed.get("verifier").asString()).isEqualTo("hmac");
        assertThat(changed.get("verifierConfig"))
                .isEqualTo(json.readTree("{\"header\": \"X-Signature\"}"));
    }

    /** Checked by the verifier that the source is to have, not by the one it has. */
    @Test
    void optionsThatDoNotFitTheNewVerifierAreRefusedAndTheVerifierStays() {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        assertRefused(
                api.change(
                        id,
                        "{\"verifier\": \"stripe\", \"verifierConfig\": {\"header\":"
                                + " \"X-Signature\"}}"),
                "verifierConfig",
                "The stripe verifier has these options and no others: toleranceSeconds.");

        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void verifierThatIsNamedAgainKeepsItsOptions() {
        String id = idOf(api.created(SHOP));

        JsonNode changed = api.changed(id, "{\"verifier\": \"hmac\", \"name\": \"b\"}");

        assertThat(changed.get("verifierConfig"))
                .isEqualTo(json.readTree("{\"header\": \"X-Shop-Signature\"}"));
    }

    @Test
    void optionsAreCheckedByTheVerifierThatTheSourceHas() {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"stripe\"}"));

        assertRefused(
                api.change(id, "{\"verifierConfig\": {\"header\": \"X-Signature\"}}"),
                "verifierConfig",
                "The stripe verifier has these options and no others: toleranceSeconds.");
        assertRefused(
                api.change(id, "{\"verifierConfig\": {\"toleranceSeconds\": 0}}"),
                "verifierConfig",
                "The stripe verifier cannot use these options: \"toleranceSeconds\" must be a whole"
                        + " number of at least 1.");
        assertThat(
                        api.changed(id, "{\"verifierConfig\": {\"toleranceSeconds\": 60}}")
                                .get("verifierConfig"))
                .isEqualTo(json.readTree("{\"toleranceSeconds\": 60}"));
        assertThat(api.row(id)).containsEntry("verifier_config", "{\"toleranceSeconds\": 60}");
    }

    @Test
    void optionsThatAreSentAsNullAreTakenAway() {
        String id =
                idOf(
                        api.created(
                                "{\"name\": \"a\", \"verifier\": \"stripe\","
                                        + " \"verifierConfig\": {\"toleranceSeconds\": 60}}"));

        JsonNode changed = api.changed(id, "{\"verifierConfig\": null}");

        assertThat(changed.get("verifierConfig")).isEqualTo(json.readTree("{}"));
        assertThat(api.row(id)).containsEntry("verifier_config", "{}");
    }

    @Test
    void optionsCannotBeTakenAwayFromAVerifierThatNeedsThem() {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        assertRefused(
                api.change(id, "{\"verifierConfig\": null}"), "verifierConfig", HEADER_IS_REQUIRED);
        assertRefused(
                api.change(id, "{\"verifierConfig\": {}}"), "verifierConfig", HEADER_IS_REQUIRED);

        assertThat(api.row(id)).isEqualTo(before);
    }

    /** From a row that was written before a verifier was taken out, or by other means. */
    @Test
    void sourceWithAVerifierThatThisPostflyDoesNotHaveCanBeGivenAnother() {
        Source source =
                data.source(
                        "acme",
                        "Acme",
                        "acme",
                        data.json("{\"version\": 2}"),
                        null,
                        DedupeMode.NONE,
                        null,
                        true);

        assertThat(api.changed(source.getId(), "{\"name\": \"Acme 2\"}").get("verifier").asString())
                .as("what does not touch the verifier is taken")
                .isEqualTo("acme");
        assertRefused(
                api.change(source.getId(), "{\"verifierConfig\": {}}"),
                "verifier",
                "The source has a verifier that this Postfly does not have. Give it one of these: "
                        + VERIFIERS
                        + ".");
        JsonNode changed = api.changed(source.getId(), "{\"verifier\": \"none\"}");
        assertThat(changed.get("verifier").asString()).isEqualTo("none");
        assertThat(changed.get("verifierConfig")).isEqualTo(json.readTree("{}"));
    }

    // How the source tells webhooks apart

    @Test
    void changeToTellingWebhooksApartByAHeaderNeedsTheHeader() {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        assertRefused(
                api.change(id, "{\"dedupeMode\": \"header\"}"), "dedupeHeader", NAME_THE_HEADER);
        assertThat(api.row(id)).isEqualTo(before);

        JsonNode changed =
                api.changed(id, "{\"dedupeMode\": \"header\", \"dedupeHeader\": \"X-Shop-Id\"}");
        assertThat(changed.get("dedupeMode").asString()).isEqualTo("header");
        assertThat(changed.get("dedupeHeader").asString()).isEqualTo("X-Shop-Id");
    }

    @Test
    void headerCanBeChangedWhileTheModeStays() {
        String id = idOf(api.created(SHOP));

        JsonNode changed = api.changed(id, "{\"dedupeHeader\": \"X-Other-Id\"}");

        assertThat(changed.get("dedupeMode").asString()).isEqualTo("header");
        assertThat(changed.get("dedupeHeader").asString()).isEqualTo("X-Other-Id");
        assertThat(api.row(id)).containsEntry("dedupe_header", "X-Other-Id");
    }

    @Test
    void headerCannotBeTakenAwayWhileTheModeNeedsIt() {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        assertRefused(api.change(id, "{\"dedupeHeader\": null}"), "dedupeHeader", NAME_THE_HEADER);
        assertRefused(
                api.change(id, "{\"dedupeMode\": \"header\", \"dedupeHeader\": null}"),
                "dedupeHeader",
                NAME_THE_HEADER);

        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"dedupeMode\": \"none\"}",
                "{\"dedupeMode\": \"body_hash\"}",
                "{\"dedupeMode\": \"provider_id\", \"dedupeHeader\": null}",
            })
    void changeToAnotherModeTakesTheHeaderAway(String change) {
        String id = idOf(api.created(SHOP));

        JsonNode changed = api.changed(id, change);

        assertThat(changed.get("dedupeMode").asString()).isNotEqualTo("header");
        assertThat(changed.get("dedupeHeader").isNull()).isTrue();
        assertThat(api.row(id)).containsEntry("dedupe_header", null);
    }

    @Test
    void headerIsRefusedWithAModeThatDoesNotUseIt() {
        String id = idOf(api.created(SHOP));
        String other = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        assertRefused(
                api.change(id, "{\"dedupeMode\": \"none\", \"dedupeHeader\": \"X-Shop-Id\"}"),
                "dedupeHeader",
                HEADER_ONLY_WITH_ITS_MODE);
        assertRefused(
                api.change(other, "{\"dedupeHeader\": \"X-Shop-Id\"}"),
                "dedupeHeader",
                HEADER_ONLY_WITH_ITS_MODE);

        assertThat(api.row(id)).isEqualTo(before);
        assertThat(api.row(other)).containsEntry("dedupe_header", null);
    }

    @Test
    void sourceTellsWebhooksApartTheNewWayFromTheNextOneOn() {
        String id =
                idOf(
                        api.created(
                                "{\"slug\": \"shop\", \"name\": \"a\", \"verifier\": \"none\","
                                        + " \"dedupeMode\": \"none\"}"));
        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.OK);
        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.OK);

        api.changed(id, "{\"dedupeMode\": \"body_hash\"}");

        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.OK);
        MvcTestResult again = api.webhook("shop", BODY);
        assertThat(again.getResponse().getHeader("Postfly-Duplicate")).isEqualTo("true");
        assertThat(api.events(id)).isEqualTo(3);
    }

    // The secret

    @Test
    void secretCanBeReplacedByAnotherOneThatIsEntered() {
        String id = idOf(api.created(SHOP));
        String byTheOld = SourceApi.hmacSha256(SHOP_SECRET, BODY);
        assertThat(api.webhook("shop", BODY, "X-Shop-Signature", byTheOld, "X-Shop-Id", "1"))
                .hasStatus(HttpStatus.OK);

        MvcTestResult result = api.change(id, "{\"secret\": \"another-secret-of-the-shop\"}");

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(textOf(result)).doesNotContain("another-secret");
        assertThat(bodyOf(result).get("secretHint").asString()).isEqualTo("shop");
        assertThat(storedSecret(id)).isEqualTo("another-secret-of-the-shop");
        assertThat(api.webhook("shop", BODY, "X-Shop-Signature", byTheOld, "X-Shop-Id", "2"))
                .as("signed with the old secret")
                .hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(
                        api.webhook(
                                "shop",
                                BODY,
                                "X-Shop-Signature",
                                SourceApi.hmacSha256("another-secret-of-the-shop", BODY),
                                "X-Shop-Id",
                                "3"))
                .as("signed with the new secret")
                .hasStatus(HttpStatus.OK);
    }

    @Test
    void secretThatIsSentAsNullIsTakenAway() {
        String id = idOf(api.created(SHOP));

        JsonNode changed = api.changed(id, "{\"secret\": null}");

        assertThat(changed.get("secretSet").booleanValue()).isFalse();
        assertThat(changed.get("secretHint").isNull()).isTrue();
        assertThat(api.row(id)).containsEntry("secret_enc", null);
        assertThat(
                        api.webhook(
                                "shop",
                                BODY,
                                "X-Shop-Signature",
                                SourceApi.hmacSha256(SHOP_SECRET, BODY)))
                .as("nothing can be verified without a secret")
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"name\": \"b\"}",
                "{\"slug\": \"shop-2\"}",
                "{\"enabled\": false}",
                "{\"verifier\": \"github\"}",
                "{\"verifier\": \"none\"}",
                "{\"verifierConfig\": {\"header\": \"X-Other\"}}",
                "{\"dedupeMode\": \"none\"}",
                "{\"dedupeHeader\": \"X-Other\"}",
            })
    void secretStaysAsItIsStoredWhenAChangeDoesNotNameIt(String change) {
        String id = idOf(api.created(SHOP));
        Object before = api.row(id).get("secret_enc");

        JsonNode changed = api.changed(id, change);

        assertThat(changed.get("secretSet").booleanValue()).isTrue();
        assertThat(api.row(id)).containsEntry("secret_enc", before);
        assertThat(storedSecret(id)).isEqualTo(SHOP_SECRET);
    }

    // What cannot be used

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "name | Give the source a name.",
                "slug | A slug has 3 to 64 characters: lowercase letters, digits and hyphens.",
                "verifier | Name the verifier of the source. There are: github, hmac, none,"
                        + " stripe.",
                "dedupeMode | The value of dedupeMode must be one of: provider_id, body_hash,"
                        + " header, none.",
                "enabled | The value of enabled must be true or false.",
            })
    void fieldThatASourceCannotBeWithoutCannotBeNull(String field, String message) {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        assertRefused(api.change(id, "{\"%s\": null}".formatted(field)), field, message);

        assertThat(api.row(id)).isEqualTo(before);
    }

    static Stream<Arguments> changesThatCannotBeUsed() {
        return Stream.of(
                Arguments.of("{\"name\": \"\"}", "name", "Give the source a name."),
                Arguments.of("{\"name\": \"  \"}", "name", "Give the source a name."),
                Arguments.of("{\"name\": 5}", "name", "The value of name must be text."),
                Arguments.of(
                        "{\"name\": \"%s\"}".formatted("x".repeat(101)),
                        "name",
                        "The name can have up to 100 characters."),
                Arguments.of("{\"slug\": \"ab\"}", "slug", SLUG_RULE),
                Arguments.of("{\"slug\": \"Shop\"}", "slug", SLUG_RULE),
                Arguments.of("{\"slug\": 5}", "slug", "The value of slug must be text."),
                Arguments.of(
                        "{\"verifier\": \"shopify\"}",
                        "verifier",
                        "There is no verifier with this name. There are: " + VERIFIERS + "."),
                Arguments.of(
                        "{\"verifier\": true}", "verifier", "The value of verifier must be text."),
                Arguments.of(
                        "{\"verifierConfig\": []}",
                        "verifierConfig",
                        "The value of verifierConfig must be a JSON object."),
                Arguments.of(
                        "{\"verifierConfig\": {\"header\": \"X S\"}}",
                        "verifierConfig",
                        "The hmac verifier cannot use these options: \"header\" must be the name of"
                                + " an HTTP header, such as X-Signature."),
                Arguments.of(
                        "{\"verifierConfig\": {\"header\": \"X-S\", \"extra\": 1}}",
                        "verifierConfig",
                        "The hmac verifier has these options and no others: header, algorithm,"
                                + " encoding, prefix."),
                Arguments.of(
                        "{\"verifier\": \"github\", \"verifierConfig\": {\"header\": \"X-S\"}}",
                        "verifierConfig",
                        "The github verifier has no options."),
                Arguments.of(
                        "{\"dedupeMode\": \"hash\"}",
                        "dedupeMode",
                        "The value of dedupeMode must be one of: provider_id, body_hash, header,"
                                + " none."),
                Arguments.of(
                        "{\"dedupeHeader\": \"X Id\"}",
                        "dedupeHeader",
                        "The value of dedupeHeader must be the name of an HTTP header, such as"
                                + " X-Request-Id."),
                Arguments.of(
                        "{\"dedupeHeader\": 5}",
                        "dedupeHeader",
                        "The value of dedupeHeader must be text."),
                Arguments.of(
                        "{\"enabled\": \"no\"}",
                        "enabled",
                        "The value of enabled must be true or false."),
                Arguments.of(
                        "{\"secret\": \"\"}",
                        "secret",
                        "The secret cannot be empty. For a source without a secret, send null or"
                                + " leave the field out."),
                Arguments.of(
                        "{\"secret\": \"s3cret \"}",
                        "secret",
                        "The secret cannot start or end with a space, and it cannot have line"
                                + " breaks or other control characters."),
                Arguments.of("{\"secret\": 5}", "secret", "The value of secret must be text."),
                Arguments.of("{\"enable\": false}", "enable", SourceApi.FIELD_NOT_TAKEN),
                Arguments.of("{\"id\": \"" + UNKNOWN_ID + "\"}", "id", SourceApi.FIELD_NOT_TAKEN),
                Arguments.of("{\"secretHint\": \"0001\"}", "secretHint", SourceApi.FIELD_NOT_TAKEN),
                Arguments.of(
                        "{\"updatedAt\": \"2020-01-01T00:00:00Z\"}",
                        "updatedAt",
                        SourceApi.FIELD_NOT_TAKEN),
                // Nothing of a request is taken when one field of it cannot be used.
                Arguments.of(
                        "{\"name\": \"New name\", \"slug\": \"new-slug\", \"enabled\": \"no\"}",
                        "enabled",
                        "The value of enabled must be true or false."),
                Arguments.of(
                        "{\"name\": \"New name\", \"secret\": \"\"}",
                        "secret",
                        "The secret cannot be empty. For a source without a secret, send null or"
                                + " leave the field out."),
                Arguments.of(
                        "{\"enabled\": false, \"dedupeMode\": \"none\", \"enable\": true}",
                        "enable",
                        SourceApi.FIELD_NOT_TAKEN));
    }

    @ParameterizedTest
    @MethodSource("changesThatCannotBeUsed")
    void changeThatCannotBeUsedIsRefusedAsInputOfItsFieldAndNothingChanges(
            String body, String field, String message) {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        assertRefused(api.change(id, body), field, message);

        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Shop", "[]", "null", "\"name\"", "{\"name\": "})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        assertThat(api.change(id, body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");

        assertThat(api.row(id)).isEqualTo(before);
    }

    // A source that does not exist

    @Test
    void changeOfASourceThatDoesNotExistIs404AndChangesNoOtherSource() {
        String id = idOf(api.created(SHOP));
        Map<String, Object> before = api.row(id);

        assertNotFound(
                api.change(UNKNOWN_ID, "{\"name\": \"b\"}"), "There is no source with this id.");
        assertNotFound(api.change(UNKNOWN_ID, "{}"), "There is no source with this id.");

        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @Test
    void changeOfOneSourceLeavesTheOthersAlone() {
        String id = idOf(api.created(SHOP));
        String other = idOf(api.created("{\"name\": \"other\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(other);

        api.changed(
                id,
                "{\"name\": \"b\", \"enabled\": false, \"secret\": null, \"dedupeMode\":"
                        + " \"none\"}");

        assertThat(api.row(other)).isEqualTo(before);
        assertThat(bodyOf(api.list()).get("items").valueStream().map(SourceApi::idOf).toList())
                .containsExactly(id, other);
    }

    // Helpers

    /** The secret of a source as it is stored, decrypted. */
    private String storedSecret(Object id) {
        String hex = (String) api.row(id).get("secret_enc");
        return cipher.decryptToString(new EncryptedValue(HexFormat.of().parseHex(hex)));
    }

    private static Map<String, Object> without(Map<String, Object> row, String... columns) {
        Map<String, Object> rest = new HashMap<>(row);
        List.of(columns).forEach(rest::remove);
        return rest;
    }
}
