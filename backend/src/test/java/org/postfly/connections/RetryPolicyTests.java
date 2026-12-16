package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.InvalidInputException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RetryPolicyTests {

    private static final JsonMapper JSON = JsonMapper.shared();

    @Test
    void defaultIsThePolicyFromThePlan() {
        assertThat(RetryPolicy.DEFAULT.maxAttempts()).isEqualTo(8);
        assertThat(RetryPolicy.DEFAULT.schedule())
                .containsExactly(
                        Duration.ofSeconds(10),
                        Duration.ofSeconds(30),
                        Duration.ofMinutes(2),
                        Duration.ofMinutes(10),
                        Duration.ofHours(1),
                        Duration.ofHours(6),
                        Duration.ofHours(12));
        assertThat(RetryPolicy.DEFAULT.jitter()).isEqualTo(0.2);
        assertThat(RetryPolicy.DEFAULT.retryOn4xx()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"1, PT10S", "2, PT30S", "3, PT2M", "4, PT10M", "5, PT1H", "6, PT6H", "7, PT12H"})
    void waitAfterAFailedTryComesFromTheSchedule(int attemptNumber, Duration wait) {
        assertThat(RetryPolicy.DEFAULT.waitAfter(attemptNumber)).isEqualTo(wait);
    }

    @ParameterizedTest
    @ValueSource(ints = {8, 9, 50, 100, Integer.MAX_VALUE})
    void lastWaitIsUsedAgainWhenThereAreMoreTriesThanWaits(int attemptNumber) {
        assertThat(RetryPolicy.DEFAULT.waitAfter(attemptNumber)).isEqualTo(Duration.ofHours(12));
    }

    @Test
    void scheduleWithOneWaitUsesItEveryTime() {
        RetryPolicy policy = new RetryPolicy(5, List.of(Duration.ofSeconds(3)), 0, false);

        assertThat(policy.waitAfter(1)).isEqualTo(Duration.ofSeconds(3));
        assertThat(policy.waitAfter(4)).isEqualTo(Duration.ofSeconds(3));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void triesAreNumberedFromOne(int attemptNumber) {
        assertThatThrownBy(() -> RetryPolicy.DEFAULT.waitAfter(attemptNumber))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultIsWrittenOutInFull() {
        JsonNode expected =
                JSON.readTree(
                        """
                        {"maxAttempts": 8,
                         "schedule": ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
                         "jitter": 0.2,
                         "retryOn4xx": false}
                        """);

        assertThat(RetryPolicy.DEFAULT.toJson()).isEqualTo(expected);
    }

    @Test
    void readsEveryField() {
        RetryPolicy policy =
                parse(
                        """
                        {"maxAttempts": 3, "schedule": ["5s", "1m"], "jitter": 0.5,
                         "retryOn4xx": true}
                        """);

        assertThat(policy)
                .isEqualTo(
                        new RetryPolicy(
                                3,
                                List.of(Duration.ofSeconds(5), Duration.ofMinutes(1)),
                                0.5,
                                true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}"})
    void nothingSetIsTheDefault(String json) {
        assertThat(parse(json)).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(RetryPolicy.parse(null)).isEqualTo(RetryPolicy.DEFAULT);
    }

    @Test
    void fieldThatIsLeftOutOrNullHasItsDefault() {
        RetryPolicy onlyAttempts = parse("{\"maxAttempts\": 3}");
        RetryPolicy withNulls =
                parse(
                        """
                        {"maxAttempts": null, "schedule": null, "jitter": 0, "retryOn4xx": null}
                        """);

        assertThat(onlyAttempts.maxAttempts()).isEqualTo(3);
        assertThat(onlyAttempts.schedule()).isEqualTo(RetryPolicy.DEFAULT.schedule());
        assertThat(onlyAttempts.jitter()).isEqualTo(0.2);
        assertThat(onlyAttempts.retryOn4xx()).isFalse();
        assertThat(withNulls.maxAttempts()).isEqualTo(8);
        assertThat(withNulls.schedule()).isEqualTo(RetryPolicy.DEFAULT.schedule());
        assertThat(withNulls.jitter()).isZero();
        assertThat(withNulls.retryOn4xx()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "1s, 1",
        "59s, 59",
        "90s, 90",
        "1m, 60",
        "2m, 120",
        "1h, 3600",
        "36h, 129600",
        "1d, 86400",
        "30d, 2592000",
        "720h, 2592000",
        "0060s, 60",
    })
    void readsAWait(String text, long seconds) {
        RetryPolicy policy = parse("{\"schedule\": [\"%s\"]}".formatted(text));

        assertThat(policy.schedule()).containsExactly(Duration.ofSeconds(seconds));
    }

    /** A wait is written in the largest unit that gives a whole number. */
    @ParameterizedTest
    @CsvSource({
        "1s, 1s",
        "60s, 1m",
        "90s, 90s",
        "120s, 2m",
        "60m, 1h",
        "90m, 90m",
        "24h, 1d",
        "36h, 36h",
        "3600s, 1h",
        "86400s, 1d",
        "2d, 2d",
    })
    void writesAWaitInItsLargestUnit(String given, String written) {
        JsonNode json = parse("{\"schedule\": [\"%s\"]}".formatted(given)).toJson();

        assertThat(json.get("schedule").get(0).stringValue()).isEqualTo(written);
    }

    @Test
    void whatIsWrittenCanBeReadAgain() {
        RetryPolicy policy =
                new RetryPolicy(
                        100, List.of(Duration.ofSeconds(1), Duration.ofDays(30)), 1.0, true);

        assertThat(RetryPolicy.parse(policy.toJson())).isEqualTo(policy);
        assertThat(RetryPolicy.parse(RetryPolicy.DEFAULT.toJson())).isEqualTo(RetryPolicy.DEFAULT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "2", "100"})
    void acceptsTheWholeRangeOfAttempts(String maxAttempts) {
        assertThat(parse("{\"maxAttempts\": " + maxAttempts + "}").maxAttempts())
                .isEqualTo(Integer.parseInt(maxAttempts));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.0", "0.25", "1", "1.0"})
    void acceptsTheWholeRangeOfJitter(String jitter) {
        assertThat(parse("{\"jitter\": " + jitter + "}").jitter())
                .isEqualTo(Double.parseDouble(jitter));
    }

    @Test
    void scheduleCannotBeChangedFromOutside() {
        RetryPolicy policy = parse("{\"schedule\": [\"5s\"]}");

        assertThatThrownBy(() -> policy.schedule().add(Duration.ZERO))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @ParameterizedTest
    @MethodSource("policiesThatAreRefused")
    void refusesAPolicyAndSaysWhy(String json, String message) {
        assertThatThrownBy(() -> parse(json))
                .isInstanceOfSatisfying(
                        InvalidInputException.class,
                        e -> assertThat(e.field()).isEqualTo("retryPolicy"))
                .hasMessageStartingWith(message)
                .satisfies(e -> assertThat(e.getMessage()).endsWith(".").doesNotEndWith(".."));
    }

    /** As every number of the API: 3.0 is the whole number three, and "3" is text. */
    @ParameterizedTest
    @CsvSource({"3.0, 3", "3e0, 3", "1E2, 100", "1.0, 1", "100.0, 100"})
    void takesAWholeNumberOfAttemptsHoweverItIsWritten(String written, int maxAttempts) {
        assertThat(parse("{\"maxAttempts\": " + written + "}").maxAttempts())
                .isEqualTo(maxAttempts);
    }

    @Test
    void scheduleCanHaveAsManyWaitsAsThereCanBeAttemptsAndNotOneMore() {
        String most = "[" + "\"10s\", ".repeat(RetryPolicy.MAX_WAITS - 1) + "\"1h\"]";
        String oneMore = "[" + "\"10s\", ".repeat(RetryPolicy.MAX_WAITS) + "\"1h\"]";

        assertThat(parse("{\"schedule\": " + most + "}").schedule())
                .hasSize(100)
                .endsWith(Duration.ofHours(1));
        assertThatThrownBy(() -> parse("{\"schedule\": " + oneMore + "}"))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("\"schedule\" can have up to 100 waits.");
    }

    /** The waits are counted before one is read: a wrong wait among too many is not named. */
    @Test
    void waitsAreCountedBeforeTheyAreRead() {
        String tooMany = "[" + "\"soon\", ".repeat(RetryPolicy.MAX_WAITS) + "\"1h\"]";

        assertThatThrownBy(() -> parse("{\"schedule\": " + tooMany + "}"))
                .hasMessage("\"schedule\" can have up to 100 waits.");
    }

    @Test
    void messagesAreWholeSentences() {
        assertThatThrownBy(() -> parse("[]")).hasMessage("The retry policy must be a JSON object.");
        assertThatThrownBy(() -> parse("{\"maxAttempts\": 0}"))
                .hasMessage("\"maxAttempts\" must be a whole number from 1 to 100.");
        assertThatThrownBy(() -> parse("{\"schedule\": []}"))
                .hasMessage(
                        "\"schedule\" must be a list with at least one wait, such as"
                                + " [\"10s\", \"2m\", \"1h\"].");
        assertThatThrownBy(() -> parse("{\"schedule\": [\"soon\"]}"))
                .hasMessage(
                        "Every wait in \"schedule\" must be a whole number and a unit, in quotes:"
                                + " s, m, h or d, for example \"30s\".");
        assertThatThrownBy(() -> parse("{\"schedule\": [\"31d\"]}"))
                .hasMessage("Every wait in \"schedule\" must be from 1 second to 30 days.");
        assertThatThrownBy(() -> parse("{\"jitter\": 2}"))
                .hasMessage("\"jitter\" must be a number from 0 to 1.");
        assertThatThrownBy(() -> parse("{\"retryOn4xx\": 1}"))
                .hasMessage("\"retryOn4xx\" must be true or false.");
    }

    /** A request can call a field anything, and as long as it likes. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"max attempts\": 3}",
                "{\"<script>\": 3}",
                "{\"max\\nAttempts\": 3}",
                "{\"\": 3}",
                "{\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\": 3}",
            })
    void nameOfAnUnknownFieldIsRepeatedOnlyIfItIsPlain(String policy) {
        assertThatThrownBy(() -> parse(policy))
                .hasMessage(
                        "Unknown field. A retry policy has \"maxAttempts\", \"schedule\","
                                + " \"jitter\" and \"retryOn4xx\".");
        assertThatThrownBy(() -> parse("{\"max_attempts\": 3}"))
                .hasMessage(
                        "Unknown field \"max_attempts\". A retry policy has \"maxAttempts\","
                                + " \"schedule\", \"jitter\" and \"retryOn4xx\".");
    }

    static Stream<Arguments> policiesThatAreRefused() {
        String attempts = "\"maxAttempts\" must be a whole number from 1 to 100";
        String list = "\"schedule\" must be a list with at least one wait";
        String wait = "Every wait in \"schedule\" must be a whole number and a unit";
        String range = "Every wait in \"schedule\" must be from 1 second to 30 days";
        String jitter = "\"jitter\" must be a number from 0 to 1";
        return Stream.of(
                Arguments.of("[]", "The retry policy must be a JSON object"),
                Arguments.of("\"default\"", "The retry policy must be a JSON object"),
                Arguments.of("8", "The retry policy must be a JSON object"),
                Arguments.of("{\"attempts\": 3}", "Unknown field \"attempts\""),
                Arguments.of("{\"maxattempts\": 3}", "Unknown field \"maxattempts\""),
                Arguments.of("{\"maxAttempts\": 3, \"backoff\": 2}", "Unknown field \"backoff\""),
                Arguments.of("{\"maxAttempts\": 0}", attempts),
                Arguments.of("{\"maxAttempts\": -1}", attempts),
                Arguments.of("{\"maxAttempts\": 101}", attempts),
                Arguments.of("{\"maxAttempts\": 3.5}", attempts),
                Arguments.of("{\"maxAttempts\": 0.0}", attempts),
                Arguments.of("{\"maxAttempts\": 100.5}", attempts),
                Arguments.of("{\"maxAttempts\": 1e3}", attempts),
                Arguments.of("{\"maxAttempts\": [3]}", attempts),
                Arguments.of("{\"maxAttempts\": \"3\"}", attempts),
                Arguments.of("{\"maxAttempts\": true}", attempts),
                Arguments.of("{\"maxAttempts\": 99999999999999999999}", attempts),
                Arguments.of("{\"schedule\": []}", list),
                Arguments.of("{\"schedule\": \"10s\"}", list),
                Arguments.of("{\"schedule\": {\"first\": \"10s\"}}", list),
                Arguments.of("{\"schedule\": 10}", list),
                Arguments.of("{\"schedule\": [10]}", wait),
                Arguments.of("{\"schedule\": [\"10\"]}", wait),
                Arguments.of("{\"schedule\": [\"s\"]}", wait),
                Arguments.of("{\"schedule\": [\"10 s\"]}", wait),
                Arguments.of("{\"schedule\": [\"10S\"]}", wait),
                Arguments.of("{\"schedule\": [\"10sec\"]}", wait),
                Arguments.of("{\"schedule\": [\"10ms\"]}", wait),
                Arguments.of("{\"schedule\": [\"1.5h\"]}", wait),
                Arguments.of("{\"schedule\": [\"-10s\"]}", wait),
                Arguments.of("{\"schedule\": [\"1h30m\"]}", wait),
                Arguments.of("{\"schedule\": [\"PT10S\"]}", wait),
                Arguments.of("{\"schedule\": [\"10s\", null]}", wait),
                Arguments.of("{\"schedule\": [\"10s\", \"\"]}", wait),
                Arguments.of("{\"schedule\": [\"1w\"]}", wait),
                Arguments.of("{\"schedule\": [\"1234567890s\"]}", wait),
                Arguments.of("{\"schedule\": [\"0s\"]}", range),
                Arguments.of("{\"schedule\": [\"31d\"]}", range),
                Arguments.of("{\"schedule\": [\"721h\"]}", range),
                Arguments.of("{\"schedule\": [\"10s\", \"999999999d\"]}", range),
                Arguments.of("{\"jitter\": -0.1}", jitter),
                Arguments.of("{\"jitter\": 1.01}", jitter),
                Arguments.of("{\"jitter\": 20}", jitter),
                Arguments.of("{\"jitter\": \"0.2\"}", jitter),
                Arguments.of("{\"jitter\": true}", jitter),
                Arguments.of("{\"retryOn4xx\": \"true\"}", "\"retryOn4xx\" must be true or false"),
                Arguments.of("{\"retryOn4xx\": 1}", "\"retryOn4xx\" must be true or false"));
    }

    private static RetryPolicy parse(String json) {
        return RetryPolicy.parse(JSON.readTree(json));
    }
}
