package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.idOf;
import static org.postfly.ApiAnswers.textOf;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.ApiAnswers;
import org.postfly.Fixtures;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.connections.Connection;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.postfly.destinations.Destination;
import org.postfly.events.Event;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The sources of the API, over HTTP: creating, reading and deleting them, and giving one a new
 * secret. Changing a source is the subject of {@link SourceChangeTests}. These tests commit their
 * rows and clean up afterwards.
 */
@IntegrationTest
class SourceEndpointTests {

    private static final String NO_SUCH_SOURCE = "There is no source with this id.";
    private static final String NOTHING_AT_THIS_URL = "The API has nothing at this URL.";
    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String SLUG_RULE =
            "A slug has 3 to 64 characters: lowercase letters, digits and hyphens.";
    private static final String VERIFIERS = "github, hmac, none, stripe";
    private static final String NAME_A_VERIFIER =
            "Name the verifier of the source. There are: " + VERIFIERS + ".";
    private static final String NO_SUCH_VERIFIER =
            "There is no verifier with this name. There are: " + VERIFIERS + ".";
    private static final String DEDUPE_MODES =
            "The value of dedupeMode must be one of: provider_id, body_hash, header, none.";
    private static final String NAME_THE_HEADER =
            "Name the header in dedupeHeader. With the dedupeMode header, the source tells"
                    + " webhooks apart by it.";
    private static final String NO_HEADER_NAME =
            "The value of dedupeHeader must be the name of an HTTP header, such as X-Request-Id.";
    private static final String HEADER_ONLY_WITH_ITS_MODE =
            "A source has a dedupeHeader only with the dedupeMode header.";
    private static final String SECRET_EMPTY =
            "The secret cannot be empty. For a source without a secret, send null or leave the"
                    + " field out.";
    private static final String SECRET_SPACES =
            "The secret cannot start or end with a space, and it cannot have line breaks or other"
                    + " control characters.";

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

    // Creating a source

    @Test
    void createsASourceWithWhatEverySourceStartsWith() {
        MvcTestResult result = api.create("{\"name\": \"Shop\", \"verifier\": \"none\"}");

        assertThat(result)
                .hasStatus(HttpStatus.CREATED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode created = bodyOf(result);
        assertThat(created.propertyNames())
                .containsExactly(
                        "id",
                        "slug",
                        "name",
                        "verifier",
                        "verifierConfig",
                        "secretSet",
                        "secretHint",
                        "dedupeMode",
                        "dedupeHeader",
                        "enabled",
                        "createdAt",
                        "updatedAt");
        assertThat(UUID.fromString(idOf(created)).version()).isEqualTo(7);
        assertThat(created.get("slug").asString())
                .as("a random slug, as SlugGenerator makes it")
                .matches("[bcdfghjklmnpqrstvwxz2456789]{16}");
        assertThat(created.get("name").asString()).isEqualTo("Shop");
        assertThat(created.get("verifier").asString()).isEqualTo("none");
        assertThat(created.get("verifierConfig")).isEqualTo(json.readTree("{}"));
        assertThat(created.get("secretSet").booleanValue()).isFalse();
        assertThat(created.get("secretHint").isNull()).isTrue();
        assertThat(created.get("dedupeMode").asString()).isEqualTo("provider_id");
        assertThat(created.get("dedupeHeader").isNull()).isTrue();
        assertThat(created.get("enabled").booleanValue()).isTrue();

        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(idOf(created)))
                .containsEntry("slug", created.get("slug").asString())
                .containsEntry("name", "Shop")
                .containsEntry("verifier", "none")
                .containsEntry("verifier_config", "{}")
                .containsEntry("secret_enc", null)
                .containsEntry("dedupe_mode", "provider_id")
                .containsEntry("dedupe_header", null)
                .containsEntry("enabled", true)
                .containsEntry(
                        "created_at",
                        Timestamp.from(Instant.parse(created.get("createdAt").asString())))
                .containsEntry(
                        "updated_at",
                        Timestamp.from(Instant.parse(created.get("updatedAt").asString())));
    }

    @Test
    void createsASourceWithEveryFieldGiven() {
        JsonNode created =
                api.created(
                        """
                        {"slug": "shop-orders", "name": "Shop orders", "verifier": "hmac",
                         "verifierConfig": {"header": "X-Shop-Signature", "encoding": "base64"},
                         "secret": "shop-signing-secret-0001", "dedupeMode": "header",
                         "dedupeHeader": "X-Shop-Delivery", "enabled": false}
                        """);

        assertThat(created.get("slug").asString()).isEqualTo("shop-orders");
        assertThat(created.get("name").asString()).isEqualTo("Shop orders");
        assertThat(created.get("verifier").asString()).isEqualTo("hmac");
        assertThat(created.get("verifierConfig"))
                .isEqualTo(
                        json.readTree(
                                "{\"header\": \"X-Shop-Signature\", \"encoding\": \"base64\"}"));
        assertThat(created.get("secretSet").booleanValue()).isTrue();
        assertThat(created.get("secretHint").asString()).isEqualTo("0001");
        assertThat(created.get("dedupeMode").asString()).isEqualTo("header");
        assertThat(created.get("dedupeHeader").asString()).isEqualTo("X-Shop-Delivery");
        assertThat(created.get("enabled").booleanValue()).isFalse();

        Map<String, Object> row = api.row(idOf(created));
        assertThat(row)
                .containsEntry("slug", "shop-orders")
                .containsEntry("name", "Shop orders")
                .containsEntry("verifier", "hmac")
                .containsEntry(
                        "verifier_config",
                        "{\"header\": \"X-Shop-Signature\", \"encoding\": \"base64\"}")
                .containsEntry("dedupe_mode", "header")
                .containsEntry("dedupe_header", "X-Shop-Delivery")
                .containsEntry("enabled", false);
        assertThat(storedSecret(idOf(created))).isEqualTo("shop-signing-secret-0001");
    }

    /** The secret is stored encrypted: its text is nowhere in the row. */
    @Test
    void secretOfANewSourceIsStoredEncrypted() {
        JsonNode created =
                api.created(
                        "{\"name\": \"a\", \"verifier\": \"github\","
                                + " \"secret\": \"shop-signing-secret-0001\"}");

        String stored = (String) api.row(idOf(created)).get("secret_enc");
        String plain =
                HexFormat.of()
                        .formatHex("shop-signing-secret-0001".getBytes(StandardCharsets.UTF_8));
        assertThat(stored).isNotNull().doesNotContain(plain);
    }

    @Test
    void fieldThatIsSentAsNullGetsWhatASourceStartsWith() {
        JsonNode created =
                api.created(
                        """
                        {"slug": null, "name": "Shop", "verifier": "github",
                         "verifierConfig": null, "secret": null, "dedupeMode": null,
                         "dedupeHeader": null, "enabled": null}
                        """);

        assertThat(created.get("slug").asString()).matches("[bcdfghjklmnpqrstvwxz2456789]{16}");
        assertThat(created.get("verifierConfig")).isEqualTo(json.readTree("{}"));
        assertThat(created.get("secretSet").booleanValue()).isFalse();
        assertThat(created.get("dedupeMode").asString()).isEqualTo("provider_id");
        assertThat(created.get("dedupeHeader").isNull()).isTrue();
        assertThat(created.get("enabled").booleanValue()).isTrue();
        assertThat(api.row(idOf(created))).containsEntry("verifier_config", "{}");
    }

    /** Among other things, the times of the answer are those that the database keeps. */
    @Test
    void answerToCreatingASourceIsTheAnswerToReadingItAfterwards() {
        MvcTestResult created =
                api.create(
                        "{\"name\": \"Shop\", \"verifier\": \"stripe\","
                                + " \"verifierConfig\": {\"toleranceSeconds\": 600},"
                                + " \"secret\": \"whsec_postfly_fixture_secret\"}");
        assertThat(created).hasStatus(HttpStatus.CREATED);

        assertThat(api.get(idOf(bodyOf(created))))
                .hasStatus(HttpStatus.OK)
                .bodyJson()
                .isStrictlyEqualTo(textOf(created));
    }

    @Test
    void nameIsStoredWithoutTheSpacesAroundItAndAnsweredThatWay() {
        JsonNode created = api.created("{\"name\": \"  Shop orders \", \"verifier\": \"none\"}");

        assertThat(created.get("name").asString()).isEqualTo("Shop orders");
        assertThat(api.row(idOf(created))).containsEntry("name", "Shop orders");
    }

    @Test
    void nameOfMoreThanAHundredCharactersIsRefused() {
        assertRefused(
                api.create("{\"name\": \"%s\", \"verifier\": \"none\"}".formatted("x".repeat(101))),
                "name",
                "The name can have up to 100 characters.");
        assertThat(
                        api.create(
                                "{\"name\": \"%s\", \"verifier\": \"none\"}"
                                        .formatted("x".repeat(100))))
                .hasStatus(HttpStatus.CREATED);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "abc",
                "github-prod",
                "0-0",
                "---",
                "a234567890123456789012345678901234567890123456789012345678901234",
            })
    void sourceCanHaveASlugOfItsOwn(String slug) {
        JsonNode created =
                api.created(
                        "{\"slug\": \"%s\", \"name\": \"a\", \"verifier\": \"none\"}"
                                .formatted(slug));

        assertThat(created.get("slug").asString()).isEqualTo(slug);
        assertThat(api.webhook(slug, BODY)).hasStatus(HttpStatus.OK);
    }

    @Test
    void slugThatAnotherSourceHasIsRefusedWith409() {
        JsonNode first =
                api.created("{\"slug\": \"shop\", \"name\": \"first\", \"verifier\": \"none\"}");

        MvcTestResult second =
                api.create("{\"slug\": \"shop\", \"name\": \"second\", \"verifier\": \"none\"}");

        assertThat(second)
                .hasStatus(HttpStatus.CONFLICT)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {"code": "slug_taken", "message": "Another source has this slug.",
                                   "details": {"field": "slug"}}}
                        """);
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(idOf(first))).containsEntry("name", "first");
    }

    static Stream<Arguments> newSourcesThatCannotBeUsed() {
        String none = "\"name\": \"a\", \"verifier\": \"none\"";
        return Stream.of(
                // The name
                Arguments.of("{}", "name", "Give the source a name."),
                Arguments.of("{\"verifier\": \"none\"}", "name", "Give the source a name."),
                Arguments.of(
                        "{\"name\": null, \"verifier\": \"none\"}",
                        "name",
                        "Give the source a name."),
                Arguments.of(
                        "{\"name\": \"\", \"verifier\": \"none\"}",
                        "name",
                        "Give the source a name."),
                Arguments.of(
                        "{\"name\": \"   \", \"verifier\": \"none\"}",
                        "name",
                        "Give the source a name."),
                Arguments.of(
                        "{\"name\": \"two\\nlines\", \"verifier\": \"none\"}",
                        "name",
                        "The name cannot have line breaks or other control characters."),
                Arguments.of(
                        "{\"name\": 5, \"verifier\": \"none\"}",
                        "name",
                        "The value of name must be text."),
                Arguments.of(
                        "{\"name\": [\"a\"], \"verifier\": \"none\"}",
                        "name",
                        "The value of name must be text."),
                // The verifier
                Arguments.of("{\"name\": \"a\"}", "verifier", NAME_A_VERIFIER),
                Arguments.of("{\"name\": \"a\", \"verifier\": null}", "verifier", NAME_A_VERIFIER),
                Arguments.of("{\"name\": \"a\", \"verifier\": \"\"}", "verifier", NO_SUCH_VERIFIER),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"GitHub\"}",
                        "verifier",
                        NO_SUCH_VERIFIER),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \" none\"}", "verifier", NO_SUCH_VERIFIER),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"shopify\"}",
                        "verifier",
                        NO_SUCH_VERIFIER),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": 7}",
                        "verifier",
                        "The value of verifier must be text."),
                // The slug
                Arguments.of("{" + none + ", \"slug\": \"\"}", "slug", SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \"ab\"}", "slug", SLUG_RULE),
                Arguments.of(
                        "{" + none + ", \"slug\": \"%s\"}".formatted("a".repeat(65)),
                        "slug",
                        SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \"Shop\"}", "slug", SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \"shop orders\"}", "slug", SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \"shop_orders\"}", "slug", SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \"shop/orders\"}", "slug", SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \" shop\"}", "slug", SLUG_RULE),
                Arguments.of("{" + none + ", \"slug\": \"läden\"}", "slug", SLUG_RULE),
                Arguments.of(
                        "{" + none + ", \"slug\": 12345}",
                        "slug",
                        "The value of slug must be text."),
                // The options of the verifier
                Arguments.of(
                        "{" + none + ", \"verifierConfig\": []}",
                        "verifierConfig",
                        "The value of verifierConfig must be a JSON object."),
                Arguments.of(
                        "{" + none + ", \"verifierConfig\": \"{}\"}",
                        "verifierConfig",
                        "The value of verifierConfig must be a JSON object."),
                Arguments.of(
                        "{" + none + ", \"verifierConfig\": {\"header\": \"X-S\"}}",
                        "verifierConfig",
                        "The none verifier has no options."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"github\","
                                + " \"verifierConfig\": {\"header\": \"X-S\"}}",
                        "verifierConfig",
                        "The github verifier has no options."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"hmac\"}",
                        "verifierConfig",
                        "The hmac verifier cannot use these options: \"header\" is required."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"hmac\", \"verifierConfig\": null}",
                        "verifierConfig",
                        "The hmac verifier cannot use these options: \"header\" is required."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"hmac\", \"verifierConfig\": {}}",
                        "verifierConfig",
                        "The hmac verifier cannot use these options: \"header\" is required."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"hmac\","
                                + " \"verifierConfig\": {\"header\": \"X-S\", \"algorithm\":"
                                + " \"md5\"}}",
                        "verifierConfig",
                        "The hmac verifier cannot use these options: \"algorithm\" must be one of:"
                                + " sha1, sha256, sha512."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"hmac\","
                                + " \"verifierConfig\": {\"header\": \"X-S\", \"tolerance\": 5}}",
                        "verifierConfig",
                        "The hmac verifier has these options and no others: header, algorithm,"
                                + " encoding, prefix."),
                Arguments.of(
                        "{\"name\": \"a\", \"verifier\": \"stripe\","
                                + " \"verifierConfig\": {\"toleranceSeconds\": 0}}",
                        "verifierConfig",
                        "The stripe verifier cannot use these options: \"toleranceSeconds\" must be"
                                + " a whole number of at least 1."),
                // How the source tells webhooks apart
                Arguments.of("{" + none + ", \"dedupeMode\": \"\"}", "dedupeMode", DEDUPE_MODES),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"PROVIDER_ID\"}",
                        "dedupeMode",
                        DEDUPE_MODES),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"providerId\"}",
                        "dedupeMode",
                        DEDUPE_MODES),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"body\"}", "dedupeMode", DEDUPE_MODES),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": 1}",
                        "dedupeMode",
                        "The value of dedupeMode must be text."),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"header\"}",
                        "dedupeHeader",
                        NAME_THE_HEADER),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"header\", \"dedupeHeader\": null}",
                        "dedupeHeader",
                        NAME_THE_HEADER),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"header\", \"dedupeHeader\": \"\"}",
                        "dedupeHeader",
                        NO_HEADER_NAME),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"header\", \"dedupeHeader\": \"X Id\"}",
                        "dedupeHeader",
                        NO_HEADER_NAME),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"header\", \"dedupeHeader\": \"X-Id:\"}",
                        "dedupeHeader",
                        NO_HEADER_NAME),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"header\", \"dedupeHeader\": 5}",
                        "dedupeHeader",
                        "The value of dedupeHeader must be text."),
                Arguments.of(
                        "{" + none + ", \"dedupeMode\": \"none\", \"dedupeHeader\": \"X-Id\"}",
                        "dedupeHeader",
                        HEADER_ONLY_WITH_ITS_MODE),
                Arguments.of(
                        "{" + none + ", \"dedupeHeader\": \"X-Id\"}",
                        "dedupeHeader",
                        HEADER_ONLY_WITH_ITS_MODE),
                // Enabled or not
                Arguments.of(
                        "{" + none + ", \"enabled\": \"true\"}",
                        "enabled",
                        "The value of enabled must be true or false."),
                Arguments.of(
                        "{" + none + ", \"enabled\": 1}",
                        "enabled",
                        "The value of enabled must be true or false."),
                // The secret
                Arguments.of("{" + none + ", \"secret\": \"\"}", "secret", SECRET_EMPTY),
                Arguments.of("{" + none + ", \"secret\": \" s3cret\"}", "secret", SECRET_SPACES),
                Arguments.of("{" + none + ", \"secret\": \"s3cret\\n\"}", "secret", SECRET_SPACES),
                Arguments.of(
                        "{" + none + ", \"secret\": \"%s\"}".formatted("s".repeat(1001)),
                        "secret",
                        "The secret can have up to 1000 characters."),
                Arguments.of(
                        "{" + none + ", \"secret\": 12345678}",
                        "secret",
                        "The value of secret must be text."),
                Arguments.of(
                        "{" + none + ", \"secret\": {\"value\": \"s3cret\"}}",
                        "secret",
                        "The value of secret must be text."),
                // Fields that the URL does not take
                Arguments.of(
                        "{" + none + ", \"enable\": false}", "enable", SourceApi.FIELD_NOT_TAKEN),
                Arguments.of("{" + none + ", \"Name\": \"b\"}", "Name", SourceApi.FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + none + ", \"id\": \"" + UNKNOWN_ID + "\"}",
                        "id",
                        SourceApi.FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + none + ", \"secretSet\": true}",
                        "secretSet",
                        SourceApi.FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + none + ", \"createdAt\": \"2020-01-01T00:00:00Z\"}",
                        "createdAt",
                        SourceApi.FIELD_NOT_TAKEN),
                Arguments.of(
                        "{" + none + ", \"dedupe_mode\": \"none\"}",
                        "dedupe_mode",
                        SourceApi.FIELD_NOT_TAKEN),
                Arguments.of("{" + none + ", \"not plain\": 1}", null, SourceApi.FIELD_NOT_TAKEN));
    }

    @ParameterizedTest
    @MethodSource("newSourcesThatCannotBeUsed")
    void newSourceThatCannotBeUsedIsRefusedAsInputOfItsFieldAndNothingIsStored(
            String body, String field, String message) {
        assertRefused(api.create(body), field, message);
        assertThat(api.rows()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Shop", "[]", "null", "\"name\"", "{\"name\": "})
    void bodyThatIsNoJsonObjectIsRefused(String body) {
        assertThat(api.create(body))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(api.rows()).isZero();
    }

    /** What is wrong with a secret is said without the secret. */
    @Test
    void refusalOfASecretDoesNotRepeatIt() {
        MvcTestResult result =
                api.create(
                        "{\"name\": \"a\", \"verifier\": \"none\","
                                + " \"secret\": \" whsec_do_not_repeat\"}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(textOf(result)).doesNotContain("whsec_do_not_repeat");
    }

    @ParameterizedTest
    @CsvSource({"provider_id", "body_hash", "none"})
    void everyDedupeModeCanBeSet(String mode) {
        JsonNode created =
                api.created(
                        "{\"name\": \"a\", \"verifier\": \"none\", \"dedupeMode\": \"%s\"}"
                                .formatted(mode));

        assertThat(created.get("dedupeMode").asString()).isEqualTo(mode);
        assertThat(created.get("dedupeHeader").isNull()).isTrue();
        assertThat(api.row(idOf(created))).containsEntry("dedupe_mode", mode);
    }

    // What a source that the API created does with webhooks

    @Test
    void sourceWithoutVerificationTakesWebhooksAtTheUrlOfItsSlug() {
        JsonNode created = api.created("{\"name\": \"Shop\", \"verifier\": \"none\"}");

        assertThat(api.webhook(created.get("slug").asString(), BODY)).hasStatus(HttpStatus.OK);
        assertThat(api.events(idOf(created))).isEqualTo(1);
    }

    @Test
    void sourceForGitHubVerifiesWebhooksWithTheSecretItWasCreatedWith() {
        JsonNode created =
                api.created(
                        "{\"slug\": \"github\", \"name\": \"GitHub\", \"verifier\": \"github\","
                                + " \"secret\": \"%s\"}".formatted(GITHUB_SECRET));

        assertThat(
                        api.webhook(
                                "github",
                                GITHUB_PING,
                                "X-Hub-Signature-256",
                                GITHUB_PING_SIGNATURE,
                                "X-GitHub-Delivery",
                                "72d3162e-cc78-11e3-81ab-4c9367dc0958"))
                .hasStatus(HttpStatus.OK);
        assertThat(api.webhook("github", BODY, "X-Hub-Signature-256", GITHUB_PING_SIGNATURE))
                .as("another body under the same signature")
                .hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(
                        jdbc.sql("SELECT verified FROM events WHERE source_id = ?")
                                .param(UUID.fromString(idOf(created)))
                                .query(Boolean.class)
                                .list())
                .containsExactly(true);
    }

    @Test
    void sourceWithAVerifierAndNoSecretRejectsEveryWebhookUntilItHasOne() {
        JsonNode created =
                api.created("{\"slug\": \"github\", \"name\": \"a\", \"verifier\": \"github\"}");

        assertThat(created.get("secretSet").booleanValue()).isFalse();
        assertThat(api.webhook("github", GITHUB_PING, "X-Hub-Signature-256", GITHUB_PING_SIGNATURE))
                .hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(api.events(idOf(created))).isZero();
    }

    @Test
    void sourceWithTheHmacVerifierUsesTheOptionsItWasCreatedWith() {
        String secret = "shop-signing-secret-0001";
        api.created(
                """
                {"slug": "shop", "name": "Shop", "verifier": "hmac", "secret": "%s",
                 "verifierConfig": {"header": "X-Shop-Signature", "prefix": "v1="}}
                """
                        .formatted(secret));
        String signature = ApiAnswers.hmacSha256(secret, BODY);

        assertThat(api.webhook("shop", BODY, "X-Shop-Signature", "v1=" + signature))
                .hasStatus(HttpStatus.OK);
        assertThat(api.webhook("shop", BODY, "X-Shop-Signature", signature))
                .as("without the prefix")
                .hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(api.webhook("shop", BODY, "X-Signature", "v1=" + signature))
                .as("in another header")
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void sourceThatTellsWebhooksApartByAHeaderStoresARepeatedOneOnce() {
        JsonNode created =
                api.created(
                        "{\"slug\": \"shop\", \"name\": \"a\", \"verifier\": \"none\","
                                + " \"dedupeMode\": \"header\", \"dedupeHeader\": \"X-Shop-Id\"}");

        assertThat(api.webhook("shop", BODY, "X-Shop-Id", "1")).hasStatus(HttpStatus.OK);
        MvcTestResult again = api.webhook("shop", BODY, "x-shop-id", "1");
        assertThat(api.webhook("shop", BODY, "X-Shop-Id", "2")).hasStatus(HttpStatus.OK);

        assertThat(again).hasStatus(HttpStatus.OK);
        assertThat(again.getResponse().getHeader("Postfly-Duplicate")).isEqualTo("true");
        assertThat(api.events(idOf(created))).isEqualTo(2);
    }

    @Test
    void sourceThatIsCreatedDisabledTakesNoWebhooks() {
        JsonNode created =
                api.created(
                        "{\"slug\": \"shop\", \"name\": \"a\", \"verifier\": \"none\","
                                + " \"enabled\": false}");

        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(api.events(idOf(created))).isZero();
    }

    // Reading

    @Test
    void listIsEmptyWhileThereIsNoSource() {
        assertThat(api.list())
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo("{\"items\": []}");
    }

    /** A list that looks narrowed would be taken for one that was. */
    @ParameterizedTest
    @CsvSource({
        "?verifier=github, verifier",
        "?enabled=true, enabled",
        "?limit=1&cursor=x, cursor",
        "?x, x",
    })
    void listTakesNoParametersAndRefusesOne(String query, String named) {
        api.created("{\"name\": \"zebra\", \"verifier\": \"none\"}");

        MvcTestResult result =
                TestAdmin.signedIn(mvc.get().uri("/api/sources" + query), session).exchange();

        assertRefused(result, named, "This URL takes no parameters.");
    }

    @Test
    void listHasEverySourceTheOldestFirstAsReadingItAnswers() {
        JsonNode first = api.created("{\"name\": \"zebra\", \"verifier\": \"none\"}");
        JsonNode second =
                api.created(
                        "{\"name\": \"apple\", \"verifier\": \"github\","
                                + " \"secret\": \"0123456789abcdef\", \"enabled\": false}");
        JsonNode third = api.created("{\"name\": \"mango\", \"verifier\": \"none\"}");

        MvcTestResult result = api.list();

        assertThat(result).hasStatus(HttpStatus.OK);
        JsonNode list = bodyOf(result);
        assertThat(list.propertyNames()).containsExactly("items");
        assertThat(list.get("items").valueStream().toList())
                .containsExactly(first, second, third)
                .containsExactly(
                        bodyOf(api.get(idOf(first))),
                        bodyOf(api.get(idOf(second))),
                        bodyOf(api.get(idOf(third))));
    }

    @Test
    void readingASourceThatDoesNotExistIs404() {
        api.created("{\"name\": \"a\", \"verifier\": \"none\"}");

        assertNotFound(api.get(UNKNOWN_ID), NO_SUCH_SOURCE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "shop", "0193a6b2-7c1e-7000-8000", "0193a6b2-7c1e-7000-8000-xyz"})
    void urlWithSomethingThatIsNoIdIs404(String id) {
        assertNotFound(api.get(id), NOTHING_AT_THIS_URL);
        assertNotFound(api.change(id, "{}"), NOTHING_AT_THIS_URL);
        assertNotFound(api.delete(id), NOTHING_AT_THIS_URL);
        assertNotFound(api.rotate(id), NOTHING_AT_THIS_URL);
    }

    @Test
    void answersAboutSourcesAreNotKeptByABrowserOrAProxy() {
        JsonNode created = api.created("{\"name\": \"a\", \"verifier\": \"none\"}");

        for (MvcTestResult result :
                List.of(api.list(), api.get(idOf(created)), api.rotate(idOf(created)))) {
            assertThat(result).hasStatus(HttpStatus.OK);
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                    .contains("no-store");
        }
    }

    // The secret in answers

    @Test
    void noAnswerHasTheSecretThatWasEnteredButEveryOneShowsItsEnd() {
        String secret = "whsec_postfly_fixture_secret";
        MvcTestResult created =
                api.create(
                        "{\"name\": \"a\", \"verifier\": \"stripe\", \"secret\": \"%s\"}"
                                .formatted(secret));
        String id = idOf(bodyOf(created));
        MvcTestResult changed = api.change(id, "{\"name\": \"b\"}");
        MvcTestResult entered = api.change(id, "{\"secret\": \"%s\"}".formatted(secret));

        for (MvcTestResult result : List.of(created, api.get(id), api.list(), changed, entered)) {
            assertThat(result.getResponse().getStatus()).isBetween(200, 201);
            assertThat(textOf(result))
                    .doesNotContain(secret)
                    .doesNotContain("fixture")
                    .contains("\"secretSet\":true")
                    .contains("\"secretHint\":\"cret\"");
        }
    }

    /** Of a short secret, its last four characters would be too large a part. */
    @Test
    void secretOfFewerThanSixteenCharactersShowsNothingOfItself() {
        JsonNode shown =
                api.created(
                        "{\"name\": \"a\", \"verifier\": \"github\","
                                + " \"secret\": \"0123456789abcdef\"}");
        JsonNode hidden =
                api.created(
                        "{\"name\": \"a\", \"verifier\": \"github\","
                                + " \"secret\": \"0123456789abcde\"}");

        assertThat(shown.get("secretHint").asString()).isEqualTo("cdef");
        assertThat(hidden.get("secretSet").booleanValue()).isTrue();
        assertThat(hidden.get("secretHint").isNull()).isTrue();
    }

    /** After a change of POSTFLY_ENCRYPTION_KEY, for example. The sources can still be read. */
    @Test
    void sourceWithASecretThatCannotBeDecryptedIsStillAnswered() {
        Source broken =
                data.source(
                        "broken",
                        "Broken",
                        "github",
                        data.json("{}"),
                        new EncryptedValue(new byte[40]),
                        DedupeMode.NONE,
                        null,
                        true);

        JsonNode read = bodyOf(api.get(broken.getId()));

        assertThat(api.list()).hasStatus(HttpStatus.OK);
        assertThat(read.get("secretSet").booleanValue()).isTrue();
        assertThat(read.get("secretHint").isNull()).isTrue();
        assertThat(
                        api.changed(broken.getId(), "{\"secret\": \"0123456789abcdef\"}")
                                .get("secretHint")
                                .asString())
                .as("and it can be given a secret that can be read")
                .isEqualTo("cdef");
    }

    // Deleting

    @Test
    void deletingASourceRemovesItWithItsConnectionsEventsAndDeliveries() {
        Source source = data.source("shop");
        Source other = data.source("other");
        Destination destination = data.destination();
        Connection connection = data.connection(source, destination);
        Connection otherConnection = data.connection(other, destination);
        Event event = data.event(source);
        data.delivery(event, connection);
        data.delivery(data.event(other), otherConnection);

        MvcTestResult result = api.delete(source.getId());

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(textOf(result)).isEmpty();
        assertThat(jdbc.sql("SELECT slug FROM sources").query(String.class).list())
                .containsExactly("other");
        assertThat(jdbc.sql("SELECT source_id FROM connections").query(UUID.class).list())
                .containsExactly(other.getId());
        assertThat(jdbc.sql("SELECT source_id FROM events").query(UUID.class).list())
                .containsExactly(other.getId());
        assertThat(jdbc.sql("SELECT connection_id FROM deliveries").query(UUID.class).list())
                .containsExactly(otherConnection.getId());
        assertThat(jdbc.sql("SELECT count(*) FROM destinations").query(Long.class).single())
                .as("the destination stays")
                .isEqualTo(1);
        assertNotFound(api.get(source.getId()), NO_SUCH_SOURCE);
        assertThat(api.webhook("shop", BODY)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(api.webhook("other", BODY)).hasStatus(HttpStatus.OK);
    }

    @Test
    void deletingASourceThatDoesNotExistIs404AndDeletesNothing() {
        JsonNode created = api.created("{\"name\": \"a\", \"verifier\": \"none\"}");

        assertNotFound(api.delete(UNKNOWN_ID), NO_SUCH_SOURCE);

        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.delete(idOf(created))).hasStatus(HttpStatus.NO_CONTENT);
        assertNotFound(api.delete(idOf(created)), NO_SUCH_SOURCE);
    }

    // A new secret

    @Test
    void newSecretIsMadeStoredEncryptedAndShownInTheAnswer() {
        JsonNode created = api.created("{\"name\": \"GitHub\", \"verifier\": \"github\"}");

        MvcTestResult result = api.rotate(idOf(created));

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode rotated = bodyOf(result);
        assertThat(rotated.propertyNames())
                .containsExactly(
                        "id",
                        "slug",
                        "name",
                        "verifier",
                        "verifierConfig",
                        "secretSet",
                        "secretHint",
                        "secret",
                        "dedupeMode",
                        "dedupeHeader",
                        "enabled",
                        "createdAt",
                        "updatedAt");
        String secret = rotated.get("secret").asString();
        assertThat(secret).matches("[A-Za-z0-9]{43}");
        assertThat(rotated.get("secretSet").booleanValue()).isTrue();
        assertThat(rotated.get("secretHint").asString()).isEqualTo(secret.substring(39));
        assertThat(storedSecret(idOf(created))).isEqualTo(secret);
        assertThat((String) api.row(idOf(created)).get("secret_enc"))
                .doesNotContain(HexFormat.of().formatHex(secret.getBytes(StandardCharsets.UTF_8)));

        JsonNode read = bodyOf(api.get(idOf(created)));
        assertThat(read.has("secret")).as("the secret is shown once").isFalse();
        assertThat(textOf(api.get(idOf(created)))).doesNotContain(secret);
        assertThat(textOf(api.list())).doesNotContain(secret);
        assertThat(withoutSecret(rotated))
                .as("but for the secret, the answer is the one to reading the source")
                .isEqualTo(read);
    }

    @Test
    void everyNewSecretIsAnotherOne() {
        JsonNode created = api.created("{\"name\": \"GitHub\", \"verifier\": \"github\"}");

        String first = bodyOf(api.rotate(idOf(created))).get("secret").asString();
        String second = bodyOf(api.rotate(idOf(created))).get("secret").asString();

        assertThat(second).isNotEqualTo(first);
        assertThat(storedSecret(idOf(created))).isEqualTo(second);
    }

    @Test
    void newSecretTakesThePlaceOfTheOldOneForTheNextWebhook() {
        String old = "shop-signing-secret-0001";
        JsonNode created =
                api.created(
                        """
                        {"slug": "shop", "name": "Shop", "verifier": "hmac", "secret": "%s",
                         "verifierConfig": {"header": "X-Shop-Signature"}}
                        """
                                .formatted(old));
        String byTheOld = ApiAnswers.hmacSha256(old, BODY);
        assertThat(api.webhook("shop", BODY, "X-Shop-Signature", byTheOld))
                .hasStatus(HttpStatus.OK);

        String secret = bodyOf(api.rotate(idOf(created))).get("secret").asString();

        assertThat(api.webhook("shop", BODY, "X-Shop-Signature", byTheOld))
                .as("signed with the old secret")
                .hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(
                        api.webhook(
                                "shop",
                                BODY,
                                "X-Shop-Signature",
                                ApiAnswers.hmacSha256(secret, BODY)))
                .as("signed with the new secret")
                .hasStatus(HttpStatus.OK);
    }

    @Test
    void newSecretChangesNothingElseOfTheSource() {
        JsonNode created =
                api.created(
                        """
                        {"slug": "shop", "name": "Shop", "verifier": "hmac", "enabled": false,
                         "verifierConfig": {"header": "X-Shop-Signature"},
                         "dedupeMode": "header", "dedupeHeader": "X-Shop-Id"}
                        """);

        JsonNode rotated = bodyOf(api.rotate(idOf(created)));

        for (String field :
                List.of(
                        "id",
                        "slug",
                        "name",
                        "verifier",
                        "verifierConfig",
                        "dedupeMode",
                        "dedupeHeader",
                        "enabled",
                        "createdAt")) {
            assertThat(rotated.get(field)).as(field).isEqualTo(created.get(field));
        }
        assertThat(Instant.parse(rotated.get("updatedAt").asString()))
                .isAfter(Instant.parse(created.get("updatedAt").asString()));
    }

    /** Someone who sends a secret here expects it to be the new one. It would not be. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"secret\": \"a-secret-of-my-own\"}",
                "{\"name\": \"b\"}",
                "[]",
                "\"a-secret-of-my-own\"",
                "5",
            })
    void requestForANewSecretThatSendsSomethingIsRefusedAndTheSecretStays(String body) {
        JsonNode created =
                api.created(
                        "{\"name\": \"a\", \"verifier\": \"github\","
                                + " \"secret\": \"0123456789abcdef\"}");

        assertRefused(
                api.rotate(idOf(created), body),
                null,
                "This URL takes no fields: Postfly makes the new secret itself. To give a source a"
                        + " secret of your own, change the source and name the secret.");

        assertThat(storedSecret(idOf(created))).isEqualTo("0123456789abcdef");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", ""})
    void requestForANewSecretCanSendAnEmptyBody(String body) {
        JsonNode created = api.created("{\"name\": \"a\", \"verifier\": \"github\"}");

        assertThat(api.rotate(idOf(created), body)).hasStatus(HttpStatus.OK);
        assertThat(api.row(idOf(created)).get("secret_enc")).isNotNull();
    }

    @Test
    void newSecretForASourceThatDoesNotExistIs404() {
        JsonNode created = api.created("{\"name\": \"a\", \"verifier\": \"github\"}");

        assertNotFound(api.rotate(UNKNOWN_ID), NO_SUCH_SOURCE);

        assertThat(api.row(idOf(created)).get("secret_enc")).isNull();
    }

    /** A record prints its fields, and what is printed can end up in a log. */
    @Test
    void textOfWhatHoldsANewSecretDoesNotShowTheSecret() {
        String secret = "aB3".repeat(14) + "z";
        Source source = data.source("shop");
        SourceController.SourceWithSecretView view =
                new SourceController.SourceWithSecretView(
                        source.getId(),
                        "shop",
                        "Shop",
                        "github",
                        data.json("{}"),
                        true,
                        "aB3z",
                        secret,
                        "none",
                        null,
                        true,
                        Instant.EPOCH,
                        Instant.EPOCH);

        assertThat(view.toString()).contains(source.getId().toString()).doesNotContain("aB3");
        assertThat(new SourceService.WithNewSecret(source, secret).toString())
                .contains(source.getId().toString())
                .doesNotContain("aB3");
    }

    // Who may

    static Stream<Arguments> requests() {
        return Stream.of(
                Arguments.of("GET", "/api/sources", null, 200),
                Arguments.of(
                        "POST", "/api/sources", "{\"name\": \"b\", \"verifier\": \"none\"}", 201),
                Arguments.of("GET", "/api/sources/{id}", null, 200),
                Arguments.of("PATCH", "/api/sources/{id}", "{\"name\": \"b\"}", 200),
                Arguments.of("POST", "/api/sources/{id}/rotate-secret", null, 200),
                Arguments.of("DELETE", "/api/sources/{id}", null, 204));
    }

    @ParameterizedTest
    @MethodSource("requests")
    void apiKeyCanDoEverythingWithSourcesAndNeedsNoCsrfToken(
            String method, String uri, String body, int status) {
        String key = TestAdmin.createKey(mvc, session);
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));

        MvcTestResult result =
                request(method, uri.replace("{id}", id), body)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result.getResponse().getStatus()).isEqualTo(status);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void nobodyGetsToTheSourcesWithoutSigningInOrAKey(
            String method, String uri, String body, int status) {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                TestAdmin.withCsrfToken(request(method, uri.replace("{id}", id), body)).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result)).doesNotContain(id);
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void keyThatWasRevokedGetsNowhere(String method, String uri, String body, int status) {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                request(method, uri.replace("{id}", id), body)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void changeBySomeoneSignedInNeedsTheCsrfToken(
            String method, String uri, String body, int status) {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                request(method, uri.replace("{id}", id), body).cookie(session).exchange();

        if (method.equals("GET")) {
            assertThat(result).hasStatus(HttpStatus.OK);
        } else {
            assertThat(result)
                    .hasStatus(HttpStatus.FORBIDDEN)
                    .bodyJson()
                    .extractingPath("$.error.code")
                    .isEqualTo("csrf_token_invalid");
        }
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({
        "PUT, /api/sources",
        "DELETE, /api/sources",
        "PATCH, /api/sources",
        "PUT, /api/sources/{id}",
        "POST, /api/sources/{id}",
        "GET, /api/sources/{id}/rotate-secret",
        "PATCH, /api/sources/{id}/rotate-secret",
    })
    void urlOfTheSourcesDoesNotTakeEveryMethod(String method, String uri) {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));
        Map<String, Object> before = api.row(id);

        MvcTestResult result =
                TestAdmin.signedIn(request(method, uri.replace("{id}", id), "{}"), session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.row(id)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"/api/sources/{id}/", "/api/sources/{id}/secret", "/api/sources/{id}/x"})
    void urlBelowASourceThatTheApiDoesNotHaveIs404(String uri) {
        String id = idOf(api.created("{\"name\": \"a\", \"verifier\": \"none\"}"));

        assertNotFound(
                mvc.get().uri(uri.replace("{id}", id)).cookie(session).exchange(),
                NOTHING_AT_THIS_URL);
    }

    // The log

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logNamesASourceByItsIdAndShowsNeitherItsSecretNorItsSlug(CapturedOutput output) {
        String entered = "entered-secret-0123456789";
        String replacement = "replacement-secret-9876543210";
        JsonNode created =
                api.created(
                        "{\"slug\": \"slug-of-the-shop\", \"name\": \"Name of the shop\","
                                + " \"verifier\": \"github\", \"secret\": \"%s\"}"
                                        .formatted(entered));
        String id = idOf(created);
        api.changed(id, "{\"secret\": \"%s\", \"enabled\": false}".formatted(replacement));
        api.changed(id, "{}");
        String made = bodyOf(api.rotate(id)).get("secret").asString();
        assertRefused(
                api.change(id, "{\"secret\": \" %s\"}".formatted(entered)),
                "secret",
                SECRET_SPACES);
        assertThat(api.delete(id)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(output)
                .contains("A source was created (id %s)".formatted(id))
                .contains("A source was changed (id %s): enabled, secret".formatted(id))
                .contains("A source got a new secret (id %s)".formatted(id))
                .contains(
                        "A source was deleted, with its connections and events (id %s)"
                                .formatted(id))
                .doesNotContain(entered)
                .doesNotContain(replacement)
                .doesNotContain(made)
                .doesNotContain("slug-of-the-shop")
                .doesNotContain("Name of the shop");
        assertThat(output.getOut().split("A source was changed", -1))
                .as("a change that names nothing is not logged")
                .hasSize(2);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatIsAskedOfASourceThatDoesNotExistIsNotLoggedAsDone(CapturedOutput output) {
        assertNotFound(api.change(UNKNOWN_ID, "{\"name\": \"b\"}"), NO_SUCH_SOURCE);
        assertNotFound(api.rotate(UNKNOWN_ID), NO_SUCH_SOURCE);
        assertNotFound(api.delete(UNKNOWN_ID), NO_SUCH_SOURCE);

        assertThat(output)
                .doesNotContain("A source was changed")
                .doesNotContain("A source got a new secret")
                .doesNotContain("A source was deleted");
    }

    // Helpers

    private MockMvcTester.MockMvcRequestBuilder request(String method, String uri, String body) {
        MockMvcTester.MockMvcRequestBuilder request =
                mvc.method(HttpMethod.valueOf(method)).uri(uri);
        return body == null
                ? request
                : request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** The secret of a source as it is stored, decrypted. */
    private String storedSecret(Object id) {
        String hex = (String) api.row(id).get("secret_enc");
        return cipher.decryptToString(new EncryptedValue(HexFormat.of().parseHex(hex)));
    }

    private JsonNode withoutSecret(JsonNode source) {
        ObjectNode copy = (ObjectNode) source.deepCopy();
        copy.remove("secret");
        return copy;
    }
}
