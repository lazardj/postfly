package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;

import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/**
 * The activity over HTTP: the answer, what the URL takes, and who may read it. What is counted in
 * which part is in {@link ActivityServiceTests}. These tests commit their rows and clean up
 * afterwards.
 */
@IntegrationTest
class ActivityEndpointTests {

    private static final String PERIOD_MESSAGE = "The value of period must be one of 24h, 7d, 30d.";
    private static final String TIME_ZONE_MESSAGE =
            "The value of timeZone must be a time zone, such as Europe/Berlin or UTC.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    private Cookie session;
    private Source source;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
        source = data.source("orders");
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // The answer

    @Test
    void answerHasTheseFieldsAndNoOthers() {
        Event event = data.event(source);
        UUID delivery =
                data.delivery(event, data.connection(source, data.destination("https://a.test")))
                        .getId();
        attemptAtTheTimeOfItsEvent(delivery, 200);

        MvcTestResult result = activity("");

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(textOf(result))
                .startsWith("{\"period\":\"24h\",\"timeZone\":\"UTC\",\"parts\":[{\"start\":\"");
        JsonNode part = partWithEvents(bodyOf(result));
        assertThat(part.toString())
                .as("these fields and no others, in this order, with numbers as numbers")
                .isEqualTo(
                        ("{\"start\":\"%s\",\"end\":\"%s\","
                                        + "\"events\":[{\"sourceId\":\"%s\",\"count\":1}],"
                                        + "\"attempts\":"
                                        + "{\"succeeded\":1,\"otherStatus\":0,\"noAnswer\":0}}")
                                .formatted(
                                        part.get("start").stringValue(),
                                        part.get("end").stringValue(),
                                        source.getId()));
    }

    @Test
    void withoutParametersItIsTheLastDayByTheHoursOfUtc() {
        Instant before = Instant.now();
        JsonNode answer = read("");
        Instant after = Instant.now();

        assertThat(answer.get("period").stringValue()).isEqualTo("24h");
        assertThat(answer.get("timeZone").stringValue()).isEqualTo("UTC");
        List<JsonNode> parts = partsOf(answer);
        assertThat(parts).hasSize(24);
        assertThat(parts)
                .allSatisfy(part -> {
                    assertThat(part.get("start").stringValue()).endsWith(":00:00Z");
                    assertThat(lengthOf(part)).isEqualTo(Duration.ofHours(1));
                });
        // The last part has the moment of the request in it, which is between these two.
        JsonNode last = parts.getLast();
        assertThat(Instant.parse(last.get("start").stringValue())).isBeforeOrEqualTo(after);
        assertThat(Instant.parse(last.get("end").stringValue())).isAfter(before);
    }

    @ParameterizedTest
    @CsvSource({"24h, 24, PT1H", "7d, 28, PT6H", "30d, 30, P1D"})
    void periodHasItsParts(String period, int parts, Duration length) {
        JsonNode answer = read("?period=" + period);

        assertThat(answer.get("period").stringValue()).isEqualTo(period);
        assertThat(partsOf(answer))
                .hasSize(parts)
                .allSatisfy(part -> assertThat(lengthOf(part)).isEqualTo(length));
    }

    @Test
    void partsBeginAtTheHoursOfTheTimeZone() {
        JsonNode answer = read("?timeZone=Asia/Kolkata");

        assertThat(answer.get("timeZone").stringValue()).isEqualTo("Asia/Kolkata");
        assertThat(partsOf(answer))
                .allSatisfy(
                        part -> assertThat(part.get("start").stringValue()).endsWith(":30:00Z"));
    }

    @Test
    void answerNamesASourceByItsIdOnly() {
        data.event(data.source("secret-slug-of-a-source"));

        assertThat(textOf(activity(""))).doesNotContain("secret-slug");
    }

    // What the URL takes

    @ParameterizedTest
    @ValueSource(strings = {"1h", "24H", "week", "7", " 7d", ""})
    void periodThatThereIsNotIsRefused(String period) {
        assertRefused(
                TestAdmin.signedIn(
                                mvc.get().uri("/api/stats/activity?period={period}", period),
                                session)
                        .exchange(),
                "period",
                PERIOD_MESSAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Mars/Olympus_Mons", "Europe", "utc", "../../etc/passwd", ""})
    void timeZoneThatThereIsNotIsRefused(String zone) {
        assertRefused(
                TestAdmin.signedIn(
                                mvc.get().uri("/api/stats/activity?timeZone={zone}", zone), session)
                        .exchange(),
                "timeZone",
                TIME_ZONE_MESSAGE);
    }

    @Test
    void parameterThatTheUrlDoesNotTakeIsRefused() {
        assertRefused(
                activity("?source=" + source.getId()),
                "source",
                "The request has a parameter that this URL does not take. It takes: period,"
                        + " timeZone.");
    }

    @Test
    void parameterThatIsThereTwiceIsRefused() {
        assertRefused(
                activity("?period=24h&period=7d"), "period", "The request can have period once.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
    void urlOfTheActivityTakesGetOnly(String method) {
        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method)).uri("/api/stats/activity"),
                                session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
    }

    // Who may

    @Test
    void apiKeyCanReadTheActivity() {
        String key = TestAdmin.createKey(mvc, session);

        MvcTestResult result =
                mvc.get()
                        .uri("/api/stats/activity?period=7d")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .bodyJson()
                .extractingPath("$.period")
                .isEqualTo("7d");
    }

    @Test
    void nobodyReadsTheActivityWithoutSigningInOrAKey() {
        data.event(source);

        MvcTestResult result = mvc.get().uri("/api/stats/activity").exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result))
                .doesNotContain("parts")
                .doesNotContain(source.getId().toString());
    }

    // Helpers

    private MvcTestResult activity(String query) {
        return TestAdmin.signedIn(mvc.get().uri("/api/stats/activity" + query), session).exchange();
    }

    /** The activity, which must be answered. */
    private JsonNode read(String query) {
        MvcTestResult result = activity(query);
        assertThat(result).as("the activity is answered").hasStatus(HttpStatus.OK);
        return bodyOf(result);
    }

    private static List<JsonNode> partsOf(JsonNode answer) {
        List<JsonNode> parts = new ArrayList<>();
        answer.get("parts").forEach(parts::add);
        return parts;
    }

    /**
     * The part with the webhook that the test stored a moment ago. That is the last part, unless
     * the hour began between the webhook and the request.
     */
    private static JsonNode partWithEvents(JsonNode answer) {
        return partsOf(answer).stream()
                .filter(part -> !part.get("events").isEmpty())
                .findFirst()
                .orElseThrow();
    }

    private static Duration lengthOf(JsonNode part) {
        return Duration.between(
                Instant.parse(part.get("start").stringValue()),
                Instant.parse(part.get("end").stringValue()));
    }

    /**
     * Stores an attempt of the delivery that got an answer with the status. It was made when its
     * event arrived, so that both are in one part.
     */
    private void attemptAtTheTimeOfItsEvent(UUID delivery, int status) {
        jdbc.sql(
                        """
                        INSERT INTO delivery_attempts
                          (delivery_id, attempt_number, status_code, attempted_at)
                        SELECT d.id, 1, ?, e.received_at
                        FROM deliveries d JOIN events e ON e.id = d.event_id
                        WHERE d.id = ?
                        """)
                .params(status, delivery)
                .update();
    }
}
