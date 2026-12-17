package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.crypto.SecretCipher;
import org.postfly.sources.verify.VerifierRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the sources of the API do that one request after another does not show: a random slug that
 * is taken, changes at the same moment, and how many database connections a request needs. These
 * tests commit their rows and clean up afterwards.
 */
@IntegrationTest
class SourceServiceTests {

    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);

    @Autowired private SourceService service;

    @Autowired private SourceRepository sources;

    @Autowired private VerifierRegistry verifiers;

    @Autowired private SecretCipher cipher;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private MockMvcTester mvc;

    @Autowired private JsonMapper json;

    private final ExecutorService others = Executors.newVirtualThreadPerTaskExecutor();

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void startEmpty() {
        data.deleteEverything();
    }

    @AfterEach
    void cleanUp() {
        others.shutdownNow();
        data.deleteEverything();
    }

    // The headers that carry the signature which a source checks

    @Test
    void signatureHeadersOfASourceAreThoseOfItsVerifierWithItsOptions() {
        Source shop = sourceWith("shop", "hmac", "{\"header\": \"X-Shop-Signature\"}");
        Source code = sourceWith("code", "github", "{}");
        Source payments = sourceWith("payments", "stripe", "{\"toleranceSeconds\": 60}");
        Source open = sourceWith("open", "none", "{}");

        assertThat(service.signatureHeadersOf(shop.getId())).containsExactly("X-Shop-Signature");
        assertThat(service.signatureHeadersOf(code.getId()))
                .containsExactlyInAnyOrder("X-Hub-Signature-256", "X-Hub-Signature");
        assertThat(service.signatureHeadersOf(payments.getId()))
                .containsExactly("Stripe-Signature");
        assertThat(service.signatureHeadersOf(open.getId())).isEmpty();
    }

    @Test
    void signatureHeadersGoByTheOptionsOfTheSourceAsTheyAreNow() {
        Source shop = sourceWith("shop", "hmac", "{\"header\": \"X-Old-Signature\"}");
        assertThat(service.signatureHeadersOf(shop.getId())).containsExactly("X-Old-Signature");

        jdbc.sql("UPDATE sources SET verifier_config = ?::jsonb WHERE id = ?")
                .params("{\"header\": \"X-New-Signature\"}", shop.getId())
                .update();

        assertThat(service.signatureHeadersOf(shop.getId())).containsExactly("X-New-Signature");
    }

    /** None of these is a reason for an event not to be shown. */
    @Test
    void sourceThatIsGoneOrCannotVerifyHasNoSignatureHeaders() {
        Source withoutAHeader = sourceWith("broken", "hmac", "{}");
        Source ofAVerifierThatIsNotThere = sourceWith("acme", "acme", "{}");

        assertThat(service.signatureHeadersOf(UUID.randomUUID())).isEmpty();
        assertThat(service.signatureHeadersOf(withoutAHeader.getId())).isEmpty();
        assertThat(service.signatureHeadersOf(ofAVerifierThatIsNotThere.getId())).isEmpty();
    }

    private Source sourceWith(String slug, String verifier, String options) {
        return data.source(
                slug,
                "Source " + slug,
                verifier,
                data.json(options),
                null,
                DedupeMode.NONE,
                null,
                true);
    }

    // A random slug that another source has

    @Test
    void randomSlugThatAnotherSourceHasIsReplacedByTheNextOne() {
        data.source("taken-by-another");
        SlugGenerator slugs = mock(SlugGenerator.class);
        when(slugs.generate()).thenReturn("taken-by-another", "taken-by-another", "still-free");
        SourceService withTheseSlugs =
                new SourceService(sources, verifiers, slugs, cipher, transaction);

        Source created =
                withTheseSlugs.create(
                        fields(
                                """
                                {"name": "Shop", "verifier": "hmac", "secret": "0123456789abcdef",
                                 "verifierConfig": {"header": "X-Shop-Signature"},
                                 "dedupeMode": "body_hash", "enabled": false}
                                """));

        verify(slugs, times(3)).generate();
        assertThat(created.getSlug()).isEqualTo("still-free");
        Source stored = sources.findBySlug("still-free").orElseThrow();
        assertThat(stored.getId()).isEqualTo(created.getId());
        assertThat(stored.getName()).as("complete, also at a later try").isEqualTo("Shop");
        assertThat(stored.getVerifier()).isEqualTo("hmac");
        assertThat(stored.getVerifierConfig())
                .isEqualTo(json.readTree("{\"header\": \"X-Shop-Signature\"}"));
        assertThat(cipher.decryptToString(stored.getSecret())).isEqualTo("0123456789abcdef");
        assertThat(stored.getDedupeMode()).isEqualTo(DedupeMode.BODY_HASH);
        assertThat(stored.isEnabled()).isFalse();
        assertThat(sources.count()).isEqualTo(2);
    }

    /** It cannot happen with slugs that are random. If it does, it is a fault, and it shows. */
    @Test
    void randomSlugThatIsTakenAtEveryTryIsAFaultAndNotTheCallersMistake() {
        data.source("taken-by-another");
        SlugGenerator slugs = mock(SlugGenerator.class);
        when(slugs.generate()).thenReturn("taken-by-another");
        SourceService withTheseSlugs =
                new SourceService(sources, verifiers, slugs, cipher, transaction);

        assertThatThrownBy(() ->
                        withTheseSlugs.create(fields("{\"name\": \"a\", \"verifier\": \"none\"}")))
                .isInstanceOf(DataIntegrityViolationException.class);

        verify(slugs, times(SourceService.SLUG_TRIES)).generate();
        assertThat(SourceService.SLUG_TRIES).isEqualTo(3);
        assertThat(sources.count()).isEqualTo(1);
    }

    @Test
    void slugOfItsOwnIsNotReplacedByARandomOne() {
        SlugGenerator slugs = mock(SlugGenerator.class);
        SourceService withTheseSlugs =
                new SourceService(sources, verifiers, slugs, cipher, transaction);

        Source created =
                withTheseSlugs.create(
                        fields("{\"slug\": \"my-own\", \"name\": \"a\", \"verifier\": \"none\"}"));

        verify(slugs, times(0)).generate();
        assertThat(created.getSlug()).isEqualTo("my-own");
    }

    // Changes at the same moment

    /**
     * The second change would fit the source as it was when both began, but not the source that the
     * first change leaves behind. It has to wait, look again, and be refused.
     */
    @Test
    void changeWaitsForAChangeOfTheSameSourceThatIsUnderWayAndSeesWhatItDid() {
        Source source =
                data.source(
                        "shop",
                        "Shop",
                        "hmac",
                        data.json("{\"header\": \"X-Shop-Signature\"}"),
                        null,
                        DedupeMode.NONE,
                        null,
                        true);
        UUID id = source.getId();

        Future<Optional<Source>> second =
                transaction.execute(tx -> {
                    Source locked = sources.lockById(id).orElseThrow();
                    Future<Optional<Source>> other =
                            others.submit(() ->
                                    service.update(
                                            id,
                                            fields(
                                                    "{\"verifierConfig\":"
                                                            + " {\"header\": \"X-Other\"}}")));
                    data.awaitThatItWaits(other);
                    locked.setVerifier("github");
                    locked.setVerifierConfig(data.json("{}"));
                    sources.saveAndFlush(locked);
                    return other;
                });

        assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("The github verifier has no options.");
        assertThat(row(id))
                .containsEntry("verifier", "github")
                .containsEntry("verifier_config", "{}");
    }

    /** Neither change is lost, although each one writes the whole source. */
    @Test
    void twoChangesOfDifferentFieldsAtTheSameMomentBothHold() throws Exception {
        UUID id = data.source("shop").getId();

        Future<Optional<Source>> second =
                transaction.execute(tx -> {
                    Source locked = sources.lockById(id).orElseThrow();
                    Future<Optional<Source>> other =
                            others.submit(() -> service.update(id, fields("{\"enabled\": false}")));
                    data.awaitThatItWaits(other);
                    locked.rename("Renamed meanwhile");
                    sources.saveAndFlush(locked);
                    return other;
                });

        assertThat(second.get(10, TimeUnit.SECONDS)).isPresent();
        assertThat(row(id))
                .containsEntry("name", "Renamed meanwhile")
                .containsEntry("enabled", false);
    }

    /** Storing an event needs its source to stay, not to stay as it is. */
    @Test
    void webhookIsNotHeldUpByAChangeOfItsSourceThatIsUnderWay() {
        UUID id = data.source("shop").getId();

        MvcTestResult webhook =
                transaction.execute(tx -> {
                    Source locked = sources.lockById(id).orElseThrow();
                    locked.rename("Renamed meanwhile");
                    sources.saveAndFlush(locked);
                    Future<MvcTestResult> other =
                            others.submit(
                                    () -> mvc.post().uri("/in/shop").content(BODY).exchange());
                    try {
                        return other.get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new AssertionError("The webhook waited for the change", e);
                    }
                });

        assertThat(webhook).hasStatus(HttpStatus.OK);
        assertThat(
                        jdbc.sql("SELECT count(*) FROM events WHERE source_id = ?")
                                .param(id)
                                .query(Long.class)
                                .single())
                .isEqualTo(1);
    }

    @Test
    void deletionWaitsForAChangeThatIsUnderWay() throws Exception {
        UUID id = data.source("shop").getId();

        Future<Boolean> deletion =
                transaction.execute(tx -> {
                    sources.lockById(id).orElseThrow();
                    Future<Boolean> other = others.submit(() -> service.delete(id));
                    data.awaitThatItWaits(other);
                    return other;
                });

        assertThat(deletion.get(10, TimeUnit.SECONDS)).isTrue();
        assertThat(sources.count()).isZero();
    }

    @Test
    void changeOfASourceThatIsDeletedMeanwhileFindsNoSource() throws Exception {
        UUID id = data.source("shop").getId();

        Future<Optional<Source>> change =
                transaction.execute(tx -> {
                    assertThat(sources.deleteWithId(id)).isEqualTo(1);
                    Future<Optional<Source>> other =
                            others.submit(() -> service.update(id, fields("{\"name\": \"b\"}")));
                    data.awaitThatItWaits(other);
                    return other;
                });

        assertThat(change.get(10, TimeUnit.SECONDS)).isEmpty();
        assertThat(sources.count()).isZero();
    }

    @Test
    void newSecretWaitsForAChangeThatIsUnderWayAndKeepsWhatItDid() throws Exception {
        UUID id = data.source("shop").getId();

        Future<Optional<SourceService.WithNewSecret>> rotation =
                transaction.execute(tx -> {
                    Source locked = sources.lockById(id).orElseThrow();
                    Future<Optional<SourceService.WithNewSecret>> other =
                            others.submit(() -> service.rotateSecret(id));
                    data.awaitThatItWaits(other);
                    locked.rename("Renamed meanwhile");
                    sources.saveAndFlush(locked);
                    return other;
                });

        String secret = rotation.get(10, TimeUnit.SECONDS).orElseThrow().secret();
        Source stored = sources.findById(id).orElseThrow();
        assertThat(stored.getName()).isEqualTo("Renamed meanwhile");
        assertThat(cipher.decryptToString(stored.getSecret())).isEqualTo(secret);
    }

    // Reading, where no HTTP is needed to show it

    @Test
    void findOfASourceThatDoesNotExistIsEmpty() {
        assertThat(service.find(UUID.randomUUID())).isEmpty();
        assertThat(service.find(null)).isEmpty();
    }

    // Database connections

    /**
     * A request that holds one connection and waits for a second one stops everything, once as many
     * such requests arrive as the pool has connections. With a pool of one connection left, such a
     * request would not be answered at all.
     */
    @Test
    void requestsAboutSourcesNeedNoMoreThanOneDatabaseConnectionAtATime() throws Exception {
        Cookie session = TestAdmin.setUp(mvc);
        String key = TestAdmin.createKey(mvc, session);
        Map<String, Object> settings = SecondPostfly.settings(database);
        // Two, because the start needs two at once. This test keeps one of them.
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                Connection kept = postfly.getBean(DataSource.class).getConnection()) {
            URI base =
                    URI.create(
                            "http://127.0.0.1:"
                                    + postfly.getEnvironment()
                                            .getRequiredProperty("local.server.port"));

            HttpResponse<String> created =
                    send(
                            key,
                            "POST",
                            base.resolve("/api/sources"),
                            "{\"slug\": \"shop\", \"name\": \"Shop\", \"verifier\": \"github\","
                                    + " \"secret\": \"0123456789abcdef\"}");
            assertThat(created.statusCode()).isEqualTo(201);
            URI source =
                    base.resolve(
                            "/api/sources/" + json.readTree(created.body()).get("id").asString());

            assertThat(send(key, "GET", base.resolve("/api/sources"), null).statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "GET", source, null).statusCode()).isEqualTo(200);
            assertThat(send(key, "PATCH", source, "{\"name\": \"b\"}").statusCode()).isEqualTo(200);
            assertThat(send(key, "PATCH", source, "{\"name\": \"\"}").statusCode()).isEqualTo(400);
            assertThat(
                            send(
                                            key,
                                            "POST",
                                            base.resolve("/api/sources"),
                                            "{\"slug\": \"shop\", \"name\": \"again\","
                                                    + " \"verifier\": \"none\"}")
                                    .statusCode())
                    .as("a slug that is taken")
                    .isEqualTo(409);
            assertThat(send(key, "POST", URI.create(source + "/rotate-secret"), null).statusCode())
                    .isEqualTo(200);
            assertThat(send(key, "DELETE", source, null).statusCode()).isEqualTo(204);
            assertThat(send(key, "DELETE", source, null).statusCode()).isEqualTo(404);
            assertThat(kept.isValid(1)).isTrue();
        }
    }

    // Helpers

    private HttpResponse<String> send(String key, String method, URI uri, String body)
            throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + key);
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonFields fields(String body) {
        JsonNode read = json.readTree(body);
        return JsonFields.of(read, SourceService.FIELDS);
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.sql(
                        """
                        SELECT name, verifier, verifier_config::text AS verifier_config, enabled
                        FROM sources
                        WHERE id = ?
                        """)
                .param(id)
                .query()
                .singleRow();
    }
}
