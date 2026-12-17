package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;
import static org.postfly.StubDestination.status;
import static org.postfly.events.EventApi.NOTHING_AT_THIS_URL;
import static org.postfly.events.EventApi.NO_SUCH_EVENT;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.StubDestination;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.delivery.AttemptRunner;
import org.postfly.sources.DedupeMode;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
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
 * One event of the API over HTTP: what is shown of it and of what became of it, its body, and who
 * may read. The list is in {@link EventListTests}. These tests commit their rows and clean up
 * afterwards.
 */
@IntegrationTest
class EventEndpointTests {

    private static final Instant NOON = Instant.parse("2026-03-01T12:00:00Z");
    private static final String UNKNOWN_ID = "0193a6b2-7c1e-7000-8000-000000000001";

    private static final String BODY_POLICY = "default-src 'none'; sandbox";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    @Autowired private EventRepository events;

    @Autowired private AttemptRunner runner;

    @Autowired private JdbcConnectionDetails database;

    private final StubDestination stub = new StubDestination();
    private Cookie session;
    private EventApi api;
    private Source source;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        api = new EventApi(mvc, session, jdbc, events);
        source = data.source("orders");
    }

    @AfterEach
    void cleanUp() {
        stub.close();
        data.deleteEverything();
    }

    // Reading an event

    @Test
    void eventIsShownWithItsHeadersAndWithoutItsBody() {
        UUID id =
                api.stored(
                        new NewEvent(
                                source.getId(),
                                "evt_1",
                                "PUT",
                                "/in/orders",
                                "a=1&b=two%20words",
                                List.of(
                                        new Header("Content-Type", "application/json"),
                                        new Header("X-Shop-Topic", "orders")),
                                "{\"card\": \"4242-in-the-body\"}".getBytes(StandardCharsets.UTF_8),
                                "application/json",
                                true),
                        Instant.parse("2026-03-01T12:00:00.123456Z"));

        MvcTestResult result = api.get(id);

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode event = bodyOf(result);
        assertThat(event.propertyNames())
                .containsExactly(
                        "id",
                        "sourceId",
                        "method",
                        "path",
                        "query",
                        "headers",
                        "contentType",
                        "bodySize",
                        "verified",
                        "dedupeKey",
                        "receivedAt",
                        "deliveries");
        assertThat(event)
                .isEqualTo(
                        json.readTree(
                                """
                                {"id": "%s", "sourceId": "%s", "method": "PUT",
                                 "path": "/in/orders", "query": "a=1&b=two%%20words",
                                 "headers": [
                                   {"name": "Content-Type", "value": "application/json",
                                    "redacted": false},
                                   {"name": "X-Shop-Topic", "value": "orders", "redacted": false}],
                                 "contentType": "application/json", "bodySize": 28,
                                 "verified": true, "dedupeKey": "evt_1",
                                 "receivedAt": "2026-03-01T12:00:00.123456Z", "deliveries": []}
                                """
                                        .formatted(id, source.getId())));
        assertThat(textOf(result)).as("the body has a URL of its own").doesNotContain("4242");
    }

    @Test
    void eventWithoutWhatAnEventCanBeWithoutIsShownWithNullsAndEmptyLists() {
        UUID id =
                api.stored(
                        new NewEvent(
                                source.getId(),
                                null,
                                "POST",
                                "/in/orders",
                                null,
                                List.of(),
                                new byte[0],
                                null,
                                false),
                        NOON);

        JsonNode event = api.got(id);

        assertThat(event.get("query").isNull()).isTrue();
        assertThat(event.get("contentType").isNull()).isTrue();
        assertThat(event.get("dedupeKey").isNull()).isTrue();
        assertThat(event.get("headers").isArray()).isTrue();
        assertThat(event.get("headers")).isEmpty();
        assertThat(event.get("deliveries").isArray()).isTrue();
        assertThat(event.get("deliveries")).isEmpty();
        assertThat(event.get("bodySize").intValue()).isZero();
        assertThat(event.get("verified").booleanValue()).isFalse();
    }

    @Test
    void headersAreShownInTheOrderAndCaseTheyWereSentIn() {
        List<Header> headers =
                List.of(
                        new Header("X-Tag", "b"),
                        new Header("content-type", "application/json"),
                        new Header("X-TAG", "a"),
                        new Header("X-Empty", ""),
                        new Header("X-Tag", "b"),
                        new Header("X-Sign", "é ✓ \"quoted\""));
        UUID id = api.stored(source, null, headers, NOON);

        JsonNode shown = api.got(id).get("headers");

        assertThat(shown)
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "X-Tag", "value": "b", "redacted": false},
                                 {"name": "content-type", "value": "application/json",
                                  "redacted": false},
                                 {"name": "X-TAG", "value": "a", "redacted": false},
                                 {"name": "X-Empty", "value": "", "redacted": false},
                                 {"name": "X-Tag", "value": "b", "redacted": false},
                                 {"name": "X-Sign", "value": "é ✓ \\"quoted\\"",
                                  "redacted": false}]
                                """));
        assertThat(shown.get(0).propertyNames()).containsExactly("name", "value", "redacted");
    }

    /** Tokens, cookies and signatures stay off the screen, the screenshot and the log. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Authorization",
                "authorization",
                "AUTHORIZATION",
                "Proxy-Authorization",
                "Cookie",
                "Set-Cookie",
                "X-Hub-Signature",
                "X-Hub-Signature-256",
                "x-hub-signature-256",
                "Stripe-Signature",
                "Postfly-Signature"
            })
    void headerThatCarriesASecretIsShownByItsNameWithoutItsValue(String name) {
        UUID id =
                api.stored(
                        source,
                        null,
                        List.of(
                                new Header("X-Before", "before"),
                                new Header(name, "s3cret-value-of-the-header"),
                                new Header("X-After", "after")),
                        NOON);

        MvcTestResult result = api.get(id);

        assertThat(bodyOf(result).get("headers"))
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "X-Before", "value": "before", "redacted": false},
                                 {"name": "%s", "value": null, "redacted": true},
                                 {"name": "X-After", "value": "after", "redacted": false}]
                                """
                                        .formatted(name)));
        assertThat(textOf(result)).doesNotContain("s3cret-value-of-the-header");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "X-Authorization",
                "Authorization-Info",
                "X-Hub-Signature-512",
                "X-Signature",
                "X-Api-Key",
                "Content-Type",
                "User-Agent"
            })
    void headerThatIsNotOneOfThoseIsShownWithItsValue(String name) {
        UUID id = api.stored(source, null, List.of(new Header(name, "value-of-it")), NOON);

        assertThat(api.got(id).get("headers"))
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "%s", "value": "value-of-it", "redacted": false}]
                                """
                                        .formatted(name)));
    }

    // The signature that the source of an event checks

    /** A source can check a signature in a header of any name, which no list can have. */
    @Test
    void headerInWhichTheSourceChecksASignatureIsShownWithoutItsValue() {
        Source shop = sourceThatChecks("shop", "X-Shop-Signature");
        UUID id =
                api.stored(
                        shop,
                        null,
                        List.of(
                                new Header("X-Before", "before"),
                                new Header("x-shop-signature", "s3cret-signature-of-the-webhook"),
                                new Header("X-After", "after")),
                        NOON);

        MvcTestResult result = api.get(id);

        assertThat(bodyOf(result).get("headers"))
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "X-Before", "value": "before", "redacted": false},
                                 {"name": "x-shop-signature", "value": null, "redacted": true},
                                 {"name": "X-After", "value": "after", "redacted": false}]
                                """));
        assertThat(textOf(result)).doesNotContain("s3cret-signature-of-the-webhook");
    }

    /** What one source checks says nothing about the webhooks of another. */
    @Test
    void headerOfThatNameIsShownWithItsValueForAnEventOfAnotherSource() {
        sourceThatChecks("shop", "X-Shop-Signature");
        UUID id = api.stored(source, null, List.of(new Header("X-Shop-Signature", "value")), NOON);

        assertThat(api.got(id).get("headers"))
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "X-Shop-Signature", "value": "value", "redacted": false}]
                                """));
    }

    /** What a source checked when an event came is not kept, so it goes by the source as it is. */
    @Test
    void headerIsTheOneThatTheSourceChecksNow() {
        Source shop = sourceThatChecks("shop", "X-Old-Signature");
        UUID id =
                api.stored(
                        shop,
                        null,
                        List.of(
                                new Header("X-Old-Signature", "old"),
                                new Header("X-New-Signature", "new")),
                        NOON);
        assertThat(api.got(id).get("headers").get(0).get("redacted").asBoolean()).isTrue();
        assertThat(api.got(id).get("headers").get(1).get("redacted").asBoolean()).isFalse();

        jdbc.sql("UPDATE sources SET verifier_config = ?::jsonb WHERE id = ?")
                .params("{\"header\": \"X-New-Signature\"}", shop.getId())
                .update();

        assertThat(api.got(id).get("headers"))
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "X-Old-Signature", "value": "old", "redacted": false},
                                 {"name": "X-New-Signature", "value": null, "redacted": true}]
                                """));
    }

    @Test
    void searchFindsAnEventByTheSignatureThatIsNotShown() {
        Source shop = sourceThatChecks("shop", "X-Shop-Signature");
        UUID id =
                api.stored(
                        shop,
                        null,
                        List.of(new Header("X-Shop-Signature", "s3cret-signature")),
                        NOON);

        assertThat(api.ids("?q=s3cret-signature")).containsExactly(id);
        assertThat(textOf(api.list("?q=s3cret-signature"))).doesNotContain("s3cret-signature");
    }

    private Source sourceThatChecks(String slug, String header) {
        return data.source(
                slug,
                "Source " + slug,
                "hmac",
                data.json("{\"header\": \"%s\"}".formatted(header)),
                null,
                DedupeMode.NONE,
                null,
                true);
    }

    @Test
    void webhookThatWasReceivedIsShownWithWhatBecameOfIt() {
        Connection connection = data.connection(source, data.destination(stub.url("/hooks")));
        stub.answer(
                StubDestination.answer(
                        500,
                        "try later",
                        new Header("Set-Cookie", "session=s3cret-of-the-destination"),
                        new Header("X-Request-Id", "req_1")),
                status(200));
        MvcTestResult received =
                mvc.post()
                        .uri("/in/orders?shop=1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\": \"order.paid\"}")
                        .header("Authorization", "Bearer s3cret-of-the-sender")
                        .header("X-Shop-Topic", "orders")
                        .exchange();
        assertThat(received).hasStatus(HttpStatus.OK);
        String id = bodyOf(received).get("id").asString();
        UUID deliveryId =
                jdbc.sql("SELECT id FROM deliveries WHERE event_id = ?")
                        .param(UUID.fromString(id))
                        .query(UUID.class)
                        .single();

        runner.run(data.claim(deliveryId));
        jdbc.sql("UPDATE deliveries SET next_attempt_at = now() WHERE id = ?")
                .param(deliveryId)
                .update();
        runner.run(data.claim(deliveryId));
        MvcTestResult result = api.get(id);

        JsonNode event = bodyOf(result);
        assertThat(event.get("sourceId").asString()).isEqualTo(source.getId().toString());
        assertThat(event.get("method").asString()).isEqualTo("POST");
        assertThat(event.get("path").asString()).isEqualTo("/in/orders");
        assertThat(event.get("query").asString()).isEqualTo("shop=1");
        assertThat(event.get("bodySize").intValue()).isEqualTo(22);
        assertThat(event.get("headers"))
                .contains(
                        json.readTree(
                                "{\"name\": \"Authorization\", \"value\": null, \"redacted\":"
                                        + " true}"),
                        json.readTree(
                                """
                                {"name": "X-Shop-Topic", "value": "orders", "redacted": false}
                                """));
        assertThat(event.get("deliveries")).hasSize(1);
        JsonNode delivery = event.get("deliveries").get(0);
        Map<String, Object> row = data.deliveryRow(deliveryId);
        assertThat(delivery.propertyNames())
                .containsExactly(
                        "id",
                        "connectionId",
                        "destinationId",
                        "state",
                        "origin",
                        "replayOf",
                        "attemptCount",
                        "nextAttemptAt",
                        "lastStatus",
                        "lastError",
                        "createdAt",
                        "updatedAt",
                        "attempts");
        assertThat(delivery.get("id").asString()).isEqualTo(deliveryId.toString());
        assertThat(delivery.get("connectionId").asString())
                .isEqualTo(connection.getId().toString());
        assertThat(delivery.get("destinationId").asString())
                .isEqualTo(connection.getDestination().getId().toString());
        assertThat(delivery.get("state").asString()).isEqualTo("SUCCEEDED");
        assertThat(delivery.get("origin").asString()).isEqualTo("ingest");
        assertThat(delivery.get("replayOf").isNull()).isTrue();
        assertThat(delivery.get("attemptCount").intValue()).isEqualTo(2);
        assertThat(delivery.get("nextAttemptAt").isNull()).isTrue();
        assertThat(delivery.get("lastStatus").intValue()).isEqualTo(200);
        assertThat(delivery.get("lastError").isNull()).isTrue();
        assertThat(Instant.parse(delivery.get("createdAt").asString()))
                .isEqualTo(((java.sql.Timestamp) row.get("created_at")).toInstant());
        assertThat(Instant.parse(delivery.get("updatedAt").asString()))
                .isEqualTo(((java.sql.Timestamp) row.get("updated_at")).toInstant());
        assertThat(delivery.get("attempts")).hasSize(2);
        JsonNode first = delivery.get("attempts").get(0);
        JsonNode second = delivery.get("attempts").get(1);
        assertThat(first.propertyNames())
                .containsExactly(
                        "id",
                        "attemptNumber",
                        "attemptedAt",
                        "statusCode",
                        "durationMs",
                        "responseHeaders",
                        "responseSnippet",
                        "error");
        assertThat(first.get("attemptNumber").intValue()).isEqualTo(1);
        assertThat(first.get("statusCode").intValue()).isEqualTo(500);
        assertThat(first.get("durationMs").isInt()).isTrue();
        assertThat(first.get("responseSnippet").asString()).isEqualTo("try later");
        assertThat(first.get("error").isNull()).isTrue();
        assertThat(first.get("responseHeaders"))
                .isEqualTo(
                        json.readTree(
                                """
                                [{"name": "Set-Cookie", "value": null, "redacted": true},
                                 {"name": "X-Request-Id", "value": "req_1", "redacted": false},
                                 {"name": "Content-Length", "value": "9", "redacted": false}]
                                """));
        assertThat(second.get("attemptNumber").intValue()).isEqualTo(2);
        assertThat(second.get("statusCode").intValue()).isEqualTo(200);
        assertThat(Instant.parse(second.get("attemptedAt").asString()))
                .isAfterOrEqualTo(Instant.parse(first.get("attemptedAt").asString()));
        assertThat(textOf(result))
                .doesNotContain("s3cret-of-the-sender")
                .doesNotContain("s3cret-of-the-destination")
                .doesNotContain("order.paid");
    }

    @Test
    void deliveriesOfAnEventComeTheOldestFirstEachWithItsAttempts() {
        Connection connection = data.connection(source, data.destination());
        Connection other = data.connection(source, data.destination("https://other.test/hooks"));
        UUID id = api.stored(source, NOON);
        UUID failed = api.delivery(id, connection, "FAILED");
        UUID filtered = api.delivery(id, other, "FILTERED");
        UUID retry = api.delivery(id, connection, "RETRYING");
        // Before anything refers to them: storing a delivery again takes its attempts with it.
        data.storeDeliveriesAgainNewestFirst(List.of(failed, filtered, retry));
        Instant nextAttemptAt = Instant.parse("2026-03-04T05:06:07.123456Z");
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET origin = 'manual_retry', replay_of = ?, attempt_count = 1,
                            next_attempt_at = ?, locked_until = now(), last_status = 503,
                            last_error = 'HTTP 503'
                        WHERE id = ?
                        """)
                .params(failed, OffsetDateTime.parse("2026-03-04T05:06:07.123456Z"), retry)
                .update();
        UUID ofAnotherEvent = api.delivery(api.stored(source, NOON), connection, "SUCCEEDED");
        // Not in the order of their numbers, and those of the deliveries in turn.
        attempt(failed, 2, 404, "[]", "gone", null);
        attempt(retry, 1, 503, "[[\"Retry-After\", \"30\"]]", "busy", null);
        attempt(failed, 1, null, null, null, "Timed out");
        attempt(ofAnotherEvent, 1, 200, "[]", "", null);

        JsonNode deliveries = api.got(id).get("deliveries");

        assertThat(deliveries)
                .extracting(delivery -> delivery.get("id").asString())
                .containsExactly(failed.toString(), filtered.toString(), retry.toString());
        assertThat(deliveries)
                .extracting(delivery -> delivery.get("state").asString())
                .containsExactly("FAILED", "FILTERED", "RETRYING");
        assertThat(deliveries.get(1).get("connectionId").asString())
                .isEqualTo(other.getId().toString());
        assertThat(deliveries.get(1).get("destinationId").asString())
                .isEqualTo(other.getDestination().getId().toString());
        assertThat(deliveries.get(1).get("attempts")).isEmpty();
        assertThat(deliveries.get(0).get("attempts"))
                .extracting(attempt -> attempt.get("attemptNumber").intValue())
                .containsExactly(1, 2);
        JsonNode retried = deliveries.get(2);
        assertThat(retried.get("origin").asString()).isEqualTo("manual_retry");
        assertThat(retried.get("replayOf").asString()).isEqualTo(failed.toString());
        assertThat(retried.get("attemptCount").intValue()).isEqualTo(1);
        assertThat(Instant.parse(retried.get("nextAttemptAt").asString())).isEqualTo(nextAttemptAt);
        assertThat(retried.get("lastStatus").intValue()).isEqualTo(503);
        assertThat(retried.get("lastError").asString()).isEqualTo("HTTP 503");
        assertThat(retried.has("lockedUntil")).isFalse();
        assertThat(retried.get("attempts")).hasSize(1);
        assertThat(retried.get("attempts").get(0).get("responseHeaders"))
                .isEqualTo(
                        json.readTree(
                                "[{\"name\": \"Retry-After\", \"value\": \"30\","
                                        + " \"redacted\": false}]"));
        assertThat(retried.get("attempts").get(0).get("responseSnippet").asString())
                .isEqualTo("busy");
    }

    @Test
    void attemptThatGotNoAnswerIsShownWithWhatWentWrong() {
        Connection connection = data.connection(source, data.destination());
        UUID id = api.stored(source, NOON);
        UUID delivery = api.delivery(id, connection, "FAILED");
        UUID attemptId = attempt(delivery, 1, null, null, null, "Timed out after 10 seconds");

        JsonNode attempt = api.got(id).get("deliveries").get(0).get("attempts").get(0);

        assertThat(attempt.get("id").asString()).isEqualTo(attemptId.toString());
        assertThat(attempt.get("statusCode").isNull()).isTrue();
        assertThat(attempt.get("durationMs").isNull()).isTrue();
        assertThat(attempt.get("responseHeaders").isNull())
                .as("no answer is not an answer without headers")
                .isTrue();
        assertThat(attempt.get("responseSnippet").isNull()).isTrue();
        assertThat(attempt.get("error").asString()).isEqualTo("Timed out after 10 seconds");
        assertThat(Instant.parse(attempt.get("attemptedAt").asString()))
                .isEqualTo(
                        jdbc.sql("SELECT attempted_at FROM delivery_attempts WHERE id = ?")
                                .param(attemptId)
                                .query(OffsetDateTime.class)
                                .single()
                                .toInstant());
    }

    @Test
    void readingAnEventThatDoesNotExistIs404() {
        api.stored(source, NOON);

        assertNotFound(api.get(UNKNOWN_ID), NO_SUCH_EVENT);
        assertNotFound(api.get(source.getId()), NO_SUCH_EVENT);
        assertNotFound(api.body(UNKNOWN_ID), NO_SUCH_EVENT);
        assertNotFound(api.body(source.getId()), NO_SUCH_EVENT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "1", "0193a6b2-7c1e-7000-8000", "null", "latest"})
    void urlWithSomethingThatIsNoIdIs404(String id) {
        assertNotFound(api.get(id), NOTHING_AT_THIS_URL);
        assertNotFound(api.body(id), NOTHING_AT_THIS_URL);
    }

    @Test
    void idInTheUrlIsTakenInCapitalsToo() {
        UUID id = api.stored(source, NOON);

        assertThat(api.got(id.toString().toUpperCase()).get("id").asString())
                .isEqualTo(id.toString());
        assertThat(api.body(id.toString().toUpperCase())).hasStatus(HttpStatus.OK);
    }

    // The body

    @Test
    void bodyIsAnsweredByteForByteAsAFileToSave() {
        byte[] body =
                "{\"type\":  \"order.paid\",\n \"sign\": \"€\"}\n".getBytes(StandardCharsets.UTF_8);
        UUID id = stored(body, "application/json; charset=utf-8");

        MvcTestResult result = api.body(id);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(body);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/octet-stream");
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"event-%s.json\"".formatted(id));
        assertThat(result.getResponse().getHeader("Content-Security-Policy"))
                .isEqualTo(BODY_POLICY);
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result.getResponse().getContentLength()).isEqualTo(body.length);
    }

    @Test
    void bodyOfBytesThatAreNoTextIsAnsweredExactly() {
        byte[] body = new byte[512];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) i;
        }
        UUID id = stored(body, "application/octet-stream");

        MvcTestResult result = api.body(id);

        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(body);
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"event-%s.bin\"".formatted(id));
    }

    @Test
    void emptyBodyIsAnsweredAsAnEmptyFile() {
        UUID id = stored(new byte[0], null);

        MvcTestResult result = api.body(id);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getContentAsByteArray()).isEmpty();
        assertThat(result.getResponse().getContentType()).isEqualTo("application/octet-stream");
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"event-%s.bin\"".formatted(id));
    }

    @Test
    void largeBodyIsAnsweredWhole() {
        byte[] body = new byte[1024 * 1024];
        new Random(3).nextBytes(body);
        UUID id = stored(body, "application/json");

        MvcTestResult result = api.body(id);

        assertThat(Arrays.equals(result.getResponse().getContentAsByteArray(), body)).isTrue();
        assertThat(api.got(id).get("bodySize").intValue()).isEqualTo(1024 * 1024);
    }

    /**
     * Anyone who knows the URL of a source can send it a page. Answered as a page, it would run in
     * the browser of the admin who opens it, with the admin's session.
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "text/html",
                "text/html; charset=utf-8",
                "TEXT/HTML",
                "application/xhtml+xml",
                "image/svg+xml",
                "text/xml",
                "application/xml",
                "text/javascript",
                "application/json",
                "text/plain",
                "application/pdf",
                "multipart/form-data; boundary=x",
                "not a content type",
                ""
            })
    void bodyIsNeverAnsweredAsWhatItsSenderSaidItIs(String contentType) {
        byte[] body = "<script>alert(document.cookie)</script>".getBytes(StandardCharsets.UTF_8);
        UUID id = stored(body, contentType);

        MvcTestResult result = api.body(id);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(body);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/octet-stream");
        assertThat(result.getResponse().getHeaders(HttpHeaders.CONTENT_TYPE)).hasSize(1);
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .matches("attachment; filename=\"event-%s\\.(json|txt|bin)\"".formatted(id));
        assertThat(result.getResponse().getHeader("Content-Security-Policy"))
                .isEqualTo(BODY_POLICY);
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "application/json | .json",
                "application/json; charset=utf-8 | .json",
                "application/json;charset=utf-8 | .json",
                "application/json ; charset=utf-8 | .json",
                "text/plain ;charset=utf-8 | .txt",
                "APPLICATION/JSON | .json",
                "' application/json ' | .json",
                "application/cloudevents+json | .json",
                "application/vnd.github+json; charset=utf-8 | .json",
                "text/plain | .txt",
                "text/plain; charset=iso-8859-1 | .txt",
                "Text/Plain | .txt",
                "application/x-www-form-urlencoded | .txt",
                "text/html | .bin",
                "text/html; charset=utf-8 | .bin",
                "application/xhtml+xml | .bin",
                "image/svg+xml | .bin",
                "application/xml | .bin",
                "text/xml | .bin",
                "application/soap+xml | .bin",
                "text/javascript | .bin",
                "application/octet-stream | .bin",
                "application/jsonp | .bin",
                "application/json5 | .bin",
                "text/json | .bin",
                "json | .bin",
                "text/plain2 | .bin",
                "text/html; type=application/json | .bin",
                "text/html; x=+json | .bin",
                "application/json\"; filename=\"evil.html | .bin",
                "'' | .bin",
                "' ' | .bin",
                "; | .bin",
            })
    void nameOfTheFileEndsByWhatTheRequestSaidTheBodyIs(String contentType, String ending) {
        assertThat(EventController.extensionFor(contentType)).isEqualTo(ending);
    }

    @Test
    void fileOfABodyOfNoStatedKindEndsAsOneOfBytes() {
        assertThat(EventController.extensionFor(null)).isEqualTo(".bin");
    }

    /** The name of the file is made of the id and of an ending that this code knows. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "application/json\"; filename=\"evil.html",
                "text/plain\r\nX-Injected: 1",
                "../../etc/passwd+json",
                "text/html\"\r\n\r\n<script>alert(1)</script>",
                "evil.html%00+json"
            })
    void nothingOfTheRequestGetsIntoTheNameOfTheFileOrIntoAHeader(String contentType) {
        UUID id = stored("{}".getBytes(StandardCharsets.UTF_8), contentType);

        MvcTestResult result = api.body(id);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .matches("attachment; filename=\"event-%s\\.(json|txt|bin)\"".formatted(id));
        assertThat(result.getResponse().getHeaderNames()).doesNotContain("X-Injected");
        for (String name : result.getResponse().getHeaderNames()) {
            assertThat(result.getResponse().getHeaders(name))
                    .as(name)
                    .noneMatch(value -> value.contains("evil") || value.contains("passwd"));
        }
    }

    @Test
    void bodyOfAnEventThatDoesNotExistIsAnsweredAsAnErrorOfTheApi() {
        MvcTestResult result = api.body(UNKNOWN_ID);

        assertThat(result)
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
        assertNotFound(result, NO_SUCH_EVENT);
    }

    // Who may

    static Stream<Arguments> requests() {
        return Stream.of(
                Arguments.of("/api/events"),
                Arguments.of("/api/events?state=FAILED&limit=5&q=s3cret-value-of-the-header"),
                Arguments.of("/api/events/{id}"),
                Arguments.of("/api/events/{id}/body"));
    }

    @ParameterizedTest
    @MethodSource("requests")
    void apiKeyCanReadEverythingAboutEvents(String uri) {
        String key = TestAdmin.createKey(mvc, session);
        UUID id = storedWithSecrets();

        MvcTestResult result =
                mvc.get()
                        .uri(uri.replace("{id}", id.toString()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
    }

    @ParameterizedTest
    @MethodSource("requests")
    void nobodyReadsAnythingAboutEventsWithoutSigningInOrAKey(String uri) {
        UUID id = storedWithSecrets();

        MvcTestResult result = mvc.get().uri(uri.replace("{id}", id.toString())).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result))
                .doesNotContain(id.toString())
                .doesNotContain("evt_do_not_show")
                .doesNotContain("4242-in-the-body");
    }

    @ParameterizedTest
    @MethodSource("requests")
    void keyThatWasRevokedReadsNothing(String uri) {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();
        UUID id = storedWithSecrets();

        MvcTestResult result =
                mvc.get()
                        .uri(uri.replace("{id}", id.toString()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(textOf(result))
                .doesNotContain("evt_do_not_show")
                .doesNotContain("4242-in-the-body");
    }

    @ParameterizedTest
    @MethodSource("requests")
    void answersAboutEventsAreNotKeptByABrowserOrAProxy(String uri) {
        UUID id = storedWithSecrets();

        MvcTestResult result =
                mvc.get().uri(uri.replace("{id}", id.toString())).cookie(session).exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    /** An event is what was received. Nothing here changes one or deletes one. */
    @ParameterizedTest
    @CsvSource({
        "POST, /api/events",
        "PUT, /api/events",
        "PATCH, /api/events",
        "DELETE, /api/events",
        "POST, /api/events/{id}",
        "PUT, /api/events/{id}",
        "PATCH, /api/events/{id}",
        "DELETE, /api/events/{id}",
        "POST, /api/events/{id}/body",
        "PUT, /api/events/{id}/body",
        "DELETE, /api/events/{id}/body",
    })
    void urlsOfTheEventsTakeNoMethodThatChangesSomething(String method, String uri) {
        UUID id = storedWithSecrets();
        byte[] before = api.body(id).getResponse().getContentAsByteArray();

        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method))
                                        .uri(uri.replace("{id}", id.toString()))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{}"),
                                session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(api.rows()).isEqualTo(1);
        assertThat(api.body(id).getResponse().getContentAsByteArray()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/events/",
                "/api/events/{id}/",
                "/api/events/{id}/headers",
                "/api/events/{id}/deliveries",
                "/api/events/{id}/body/",
                "/api/events/{id}/body/raw",
                "/api/events/{id}/body.json"
            })
    void urlBelowTheEventsThatTheApiDoesNotHaveIs404(String uri) {
        UUID id = api.stored(source, NOON);

        assertNotFound(
                mvc.get().uri(uri.replace("{id}", id.toString())).cookie(session).exchange(),
                NOTHING_AT_THIS_URL);
    }

    // Database connections

    /**
     * A request that holds one connection and waits for a second one stops everything, once as many
     * such requests arrive as the pool has connections. With a pool of one connection left, such a
     * request would not be answered at all.
     */
    @Test
    void readingEventsNeedsNoMoreThanOneDatabaseConnectionAtATime() throws Exception {
        String key = TestAdmin.createKey(mvc, session);
        Connection connection = data.connection(source, data.destination());
        UUID id =
                api.stored(
                        source,
                        "evt_1",
                        List.of(new Header("X-Shop-Topic", "orders")),
                        Instant.now().minusSeconds(60));
        UUID delivery = api.delivery(id, connection, "FAILED");
        attempt(delivery, 1, 500, "[[\"Set-Cookie\", \"a=1\"]]", "no", null);
        api.storedInBulk(source, 60, NOON);
        Map<String, Object> settings = SecondPostfly.settings(database);
        // Two, because the start needs two at once. This test keeps one of them.
        settings.put("spring.datasource.hikari.maximum-pool-size", "2");
        settings.put("spring.datasource.hikari.connection-timeout", "3000");

        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run();
                java.sql.Connection kept = postfly.getBean(DataSource.class).getConnection();
                HttpClient http = HttpClient.newHttpClient()) {
            String all =
                    "http://127.0.0.1:"
                            + postfly.getEnvironment().getRequiredProperty("local.server.port")
                            + "/api/events";

            HttpResponse<String> firstPage = send(http, key, all);
            assertThat(firstPage.statusCode()).isEqualTo(200);
            JsonNode page = json.readTree(firstPage.body());
            assertThat(page.get("items")).hasSize(50);
            assertThat(page.get("items").get(0).get("deliveryCounts").get("failed").intValue())
                    .isEqualTo(1);
            assertThat(send(http, key, all + "?cursor=" + page.get("nextCursor").asString()).body())
                    .contains("\"nextCursor\":null");
            assertThat(
                            send(
                                            http,
                                            key,
                                            all
                                                    + "?source=%s&state=FAILED&q=orders&limit=5"
                                                            .formatted(source.getId())
                                                    + "&from=2020-01-01T00:00:00Z"
                                                    + "&to=2100-01-01T00:00:00Z")
                                    .body())
                    .contains(id.toString());
            assertThat(send(http, key, all + "?state=none").statusCode()).isEqualTo(400);
            HttpResponse<String> one = send(http, key, all + "/" + id);
            assertThat(one.statusCode()).isEqualTo(200);
            assertThat(one.body()).contains("\"attemptNumber\":1").contains("Set-Cookie");
            assertThat(send(http, key, all + "/" + id + "/body").body()).isEqualTo("{}");
            assertThat(send(http, key, all + "/" + UNKNOWN_ID).statusCode()).isEqualTo(404);
            assertThat(send(http, key, all + "/" + UNKNOWN_ID + "/body").statusCode())
                    .isEqualTo(404);
            assertThat(kept.isValid(1)).isTrue();
        }
    }

    // Helpers

    private UUID stored(byte[] body, String contentType) {
        return api.stored(
                new NewEvent(
                        source.getId(),
                        null,
                        "POST",
                        "/in/orders",
                        null,
                        List.of(),
                        body,
                        contentType,
                        true),
                NOON);
    }

    /** An event with a delivery that failed, and with things in it that not everyone may see. */
    private UUID storedWithSecrets() {
        UUID id =
                api.stored(
                        new NewEvent(
                                source.getId(),
                                "evt_do_not_show",
                                "POST",
                                "/in/orders",
                                null,
                                List.of(new Header("X-Api-Token", "s3cret-value-of-the-header")),
                                "{\"card\": \"4242-in-the-body\"}".getBytes(StandardCharsets.UTF_8),
                                "application/json",
                                true),
                        NOON);
        api.delivery(id, data.connection(source, data.destination()), "FAILED");
        return id;
    }

    private UUID attempt(
            UUID deliveryId,
            int number,
            Integer status,
            String responseHeaders,
            String snippet,
            String error) {
        return jdbc.sql(
                        """
                        INSERT INTO delivery_attempts
                          (delivery_id, attempt_number, status_code, duration_ms,
                           response_headers, response_snippet, error)
                        VALUES (?, ?, ?, ?, ?::jsonb, ?, ?)
                        RETURNING id
                        """)
                .params(
                        deliveryId,
                        number,
                        status,
                        status == null ? null : 12,
                        responseHeaders,
                        snippet,
                        error)
                .query(UUID.class)
                .single();
    }

    private static HttpResponse<String> send(HttpClient http, String key, String uri)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(uri))
                        .header("Authorization", "Bearer " + key)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
