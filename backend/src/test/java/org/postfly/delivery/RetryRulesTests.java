package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import org.postfly.connections.RetryPolicy;

class RetryRulesTests {

    private static final Instant NOW = Instant.parse("2026-03-06T12:00:00Z");

    /** The middle of the jitter: the wait is exactly the one of the schedule. */
    private static final double NO_SHIFT = 0.5;

    private static final RetryPolicy POLICY = RetryPolicy.DEFAULT;
    private static final RetryPolicy RETRY_4XX =
            new RetryPolicy(8, RetryPolicy.DEFAULT.schedule(), 0.2, true);
    private static final RetryPolicy NO_JITTER =
            new RetryPolicy(8, RetryPolicy.DEFAULT.schedule(), 0, false);

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 202, 204, 206, 250, 299})
    void answerWith2xxIsDelivered(int status) {
        assertThat(decide(status(status), 1, POLICY)).isEqualTo(new DeliveryOutcome.Succeeded());
        assertThat(decide(status(status), 1, RETRY_4XX)).isEqualTo(new DeliveryOutcome.Succeeded());
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 501, 502, 503, 504, 507, 529, 599})
    void answerThatCanPassIsTriedAgain(int status) {
        assertThat(decide(status(status), 1, POLICY)).isEqualTo(retryIn(Duration.ofSeconds(10)));
        assertThat(decide(status(status), 1, RETRY_4XX)).isEqualTo(retryIn(Duration.ofSeconds(10)));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 405, 407, 409, 410, 413, 415, 422, 428, 430, 499})
    void other4xxFailsUnlessThePolicySaysOtherwise(int status) {
        assertThat(decide(status(status), 1, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(status), 1, RETRY_4XX)).isEqualTo(retryIn(Duration.ofSeconds(10)));
    }

    @ParameterizedTest
    @ValueSource(ints = {300, 301, 302, 303, 304, 307, 308, 399})
    void redirectFailsWhateverThePolicy(int status) {
        assertThat(decide(status(status), 1, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(status), 1, RETRY_4XX)).isEqualTo(new DeliveryOutcome.Failed());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 1, 99, 100, 101, 103, 199, 600, 700, 999, 1000, 2000, 4290, 5000})
    void statusOutsideTheKnownRangesFails(int status) {
        assertThat(decide(status(status), 1, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(status), 1, RETRY_4XX)).isEqualTo(new DeliveryOutcome.Failed());
    }

    @Test
    void failureThatCanPassIsTriedAgain() {
        AttemptResult timeout = new AttemptResult.Failure("Timed out after 10000 ms", true, 10_000);

        assertThat(decide(timeout, 1, POLICY)).isEqualTo(retryIn(Duration.ofSeconds(10)));
    }

    @Test
    void failureThatStaysFailsWhateverThePolicy() {
        AttemptResult blocked = new AttemptResult.Failure("The address is blocked", false, null);

        assertThat(decide(blocked, 1, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(blocked, 1, RETRY_4XX)).isEqualTo(new DeliveryOutcome.Failed());
    }

    @ParameterizedTest
    @CsvSource({"1, PT10S", "2, PT30S", "3, PT2M", "4, PT10M", "5, PT1H", "6, PT6H", "7, PT12H"})
    void waitGrowsWithEveryAttemptAsTheScheduleSays(int attemptNumber, Duration wait) {
        assertThat(decide(status(503), attemptNumber, POLICY)).isEqualTo(retryIn(wait));
    }

    @Test
    void lastWaitOfTheScheduleIsUsedAgainWhenThereAreMoreAttemptsThanWaits() {
        RetryPolicy policy =
                new RetryPolicy(
                        6, List.of(Duration.ofSeconds(5), Duration.ofMinutes(1)), 0.2, false);

        assertThat(decide(status(503), 1, policy)).isEqualTo(retryIn(Duration.ofSeconds(5)));
        assertThat(decide(status(503), 2, policy)).isEqualTo(retryIn(Duration.ofMinutes(1)));
        assertThat(decide(status(503), 3, policy)).isEqualTo(retryIn(Duration.ofMinutes(1)));
        assertThat(decide(status(503), 5, policy)).isEqualTo(retryIn(Duration.ofMinutes(1)));
        assertThat(decide(status(503), 6, policy)).isEqualTo(new DeliveryOutcome.Failed());
    }

    @Test
    void lastAllowedAttemptThatFailsIsTheEnd() {
        assertThat(decide(status(503), 7, POLICY)).isInstanceOf(DeliveryOutcome.Retry.class);
        assertThat(decide(status(503), 8, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(new AttemptResult.Failure("Timed out", true, 10_000), 8, POLICY))
                .isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(404), 8, RETRY_4XX)).isEqualTo(new DeliveryOutcome.Failed());
    }

    @Test
    void lastAllowedAttemptThatSucceedsIsDelivered() {
        assertThat(decide(status(200), 8, POLICY)).isEqualTo(new DeliveryOutcome.Succeeded());
    }

    @Test
    void attemptBeyondTheAllowedNumberIsJudgedLikeTheLastOne() {
        // Possible when the policy was made stricter while the delivery was waiting.
        assertThat(decide(status(503), 9, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(503), 100, POLICY)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(200), 9, POLICY)).isEqualTo(new DeliveryOutcome.Succeeded());
    }

    @Test
    void policyWithOneAttemptNeverRetries() {
        RetryPolicy once = new RetryPolicy(1, List.of(Duration.ofSeconds(10)), 0.2, true);

        assertThat(decide(status(503), 1, once)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(404), 1, once)).isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(204), 1, once)).isEqualTo(new DeliveryOutcome.Succeeded());
    }

    @ParameterizedTest
    @CsvSource({
        "0.0, 8000",
        "0.25, 9000",
        "0.5, 10000",
        "0.75, 11000",
        "0.999, 11996",
    })
    void jitterMovesTheWaitByUpToItsPartInEitherDirection(double roll, long waitMs) {
        assertThat(RetryRules.decide(status(503), 1, POLICY, NOW, roll))
                .isEqualTo(retryIn(Duration.ofMillis(waitMs)));
    }

    @Test
    void jitterIsAPartOfEachWaitNotAFixedTime() {
        assertThat(RetryRules.decide(status(503), 5, POLICY, NOW, 0))
                .isEqualTo(retryIn(Duration.ofMinutes(48)));
        assertThat(RetryRules.decide(status(503), 5, POLICY, NOW, 0.75))
                .isEqualTo(retryIn(Duration.ofMinutes(66)));
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 0.1, 0.5, 0.9, 0.999999})
    void policyWithoutJitterWaitsExactlyAsScheduled(double roll) {
        assertThat(RetryRules.decide(status(503), 2, NO_JITTER, NOW, roll))
                .isEqualTo(retryIn(Duration.ofSeconds(30)));
    }

    @Test
    void fullJitterCanBringTheWaitDownToNothingAndUpToTwice() {
        RetryPolicy full = new RetryPolicy(8, List.of(Duration.ofSeconds(10)), 1, false);

        assertThat(RetryRules.decide(status(503), 1, full, NOW, 0))
                .isEqualTo(retryIn(Duration.ZERO));
        assertThat(RetryRules.decide(status(503), 1, full, NOW, 0.5))
                .isEqualTo(retryIn(Duration.ofSeconds(10)));
        assertThat(RetryRules.decide(status(503), 1, full, NOW, 0.9999))
                .isEqualTo(retryIn(Duration.ofMillis(19_998)));
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.1, 1, 1.5, Double.NaN, Double.POSITIVE_INFINITY})
    void rollOutsideItsRangeIsAMistakeOfTheCaller(double roll) {
        assertThatThrownBy(() -> RetryRules.decide(status(503), 1, POLICY, NOW, roll))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
        // The scheduled wait after the first attempt is 10 seconds.
        "20, 20000",
        "39, 39000",
        "40, 40000",
        "11, 11000",
    })
    void destinationCanAskForALongerWait(String retryAfter, long waitMs) {
        assertThat(decide(status(503, "Retry-After", retryAfter), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofMillis(waitMs)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"41", "120", "86400", "999999999999999999999999"})
    void longerWaitIsLimitedToFourTimesTheScheduledOne(String retryAfter) {
        assertThat(decide(status(503, "Retry-After", retryAfter), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofSeconds(40)));
    }

    @Test
    void limitOfALongerWaitGrowsWithTheSchedule() {
        // The scheduled wait after the third attempt is 2 minutes, so the limit is 8 minutes.
        assertThat(decide(status(503, "Retry-After", "300"), 3, POLICY))
                .isEqualTo(retryIn(Duration.ofMinutes(5)));
        assertThat(decide(status(503, "Retry-After", "480"), 3, POLICY))
                .isEqualTo(retryIn(Duration.ofMinutes(8)));
        assertThat(decide(status(503, "Retry-After", "481"), 3, POLICY))
                .isEqualTo(retryIn(Duration.ofMinutes(8)));
        // After the seventh attempt the scheduled wait is 12 hours and the limit is 48.
        assertThat(decide(status(503, "Retry-After", "86400"), 7, POLICY))
                .isEqualTo(retryIn(Duration.ofHours(24)));
        assertThat(decide(status(503, "Retry-After", "200000"), 7, POLICY))
                .isEqualTo(retryIn(Duration.ofHours(48)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "5", "9", "10"})
    void destinationCannotAskForAShorterWait(String retryAfter) {
        assertThat(decide(status(503, "Retry-After", retryAfter), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofSeconds(10)));
    }

    @Test
    void shorterWaitThanTheJitterGaveIsIgnoredToo() {
        // The jitter gives 12 seconds here. The destination asks for 11.
        assertThat(RetryRules.decide(status(503, "Retry-After", "11"), 1, POLICY, NOW, 0.999999))
                .isEqualTo(retryIn(Duration.ofMillis(12_000)));
        // The jitter gives 8 seconds. The destination asks for 9 and gets them.
        assertThat(RetryRules.decide(status(503, "Retry-After", "9"), 1, POLICY, NOW, 0))
                .isEqualTo(retryIn(Duration.ofSeconds(9)));
    }

    @Test
    void limitOfALongerWaitDoesNotMoveWithTheJitter() {
        assertThat(RetryRules.decide(status(503, "Retry-After", "3600"), 1, POLICY, NOW, 0))
                .isEqualTo(retryIn(Duration.ofSeconds(40)));
        assertThat(RetryRules.decide(status(503, "Retry-After", "3600"), 1, POLICY, NOW, 0.99))
                .isEqualTo(retryIn(Duration.ofSeconds(40)));
    }

    @Test
    void destinationCanNameTheTimeOfTheNextAttempt() {
        assertThat(decide(status(429, "Retry-After", "Fri, 06 Mar 2026 12:00:25 GMT"), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofSeconds(25)));
        assertThat(decide(status(429, "Retry-After", "Fri, 06 Mar 2026 18:00:00 GMT"), 1, POLICY))
                .as("limited like a number of seconds")
                .isEqualTo(retryIn(Duration.ofSeconds(40)));
        assertThat(decide(status(429, "Retry-After", "Fri, 06 Mar 2026 11:00:00 GMT"), 1, POLICY))
                .as("a time that has passed")
                .isEqualTo(retryIn(Duration.ofSeconds(10)));
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 503})
    void longerWaitCountsForEveryAnswerThatIsTriedAgain(int status) {
        assertThat(decide(status(status, "Retry-After", "30"), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofSeconds(30)));
    }

    @Test
    void longerWaitCountsForA4xxThatThePolicyRetries() {
        assertThat(decide(status(404, "Retry-After", "30"), 1, RETRY_4XX))
                .isEqualTo(retryIn(Duration.ofSeconds(30)));
    }

    @Test
    void retryAfterDoesNotMakeAnAnswerRetryable() {
        assertThat(decide(status(404, "Retry-After", "30"), 1, POLICY))
                .isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(301, "Retry-After", "30"), 1, POLICY))
                .isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(503, "Retry-After", "30"), 8, POLICY))
                .as("the attempts are used up")
                .isEqualTo(new DeliveryOutcome.Failed());
        assertThat(decide(status(200, "Retry-After", "30"), 1, POLICY))
                .isEqualTo(new DeliveryOutcome.Succeeded());
    }

    @ParameterizedTest
    @ValueSource(strings = {"retry-after", "RETRY-AFTER", "Retry-after"})
    void headerNameCanBeInAnyCase(String name) {
        assertThat(decide(status(503, name, "30"), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofSeconds(30)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "soon", "-30", "1.5", "30s", "2026-03-06T12:01:00Z"})
    void retryAfterThatCannotBeReadIsIgnored(String retryAfter) {
        assertThat(decide(status(503, "Retry-After", retryAfter), 1, POLICY))
                .isEqualTo(retryIn(Duration.ofSeconds(10)));
    }

    @Test
    void firstRetryAfterCountsWhenThereAreSeveral() {
        AttemptResult answer =
                new AttemptResult.Response(
                        503,
                        List.of(
                                new Header("X-Retry-After", "39"),
                                new Header("Retry-After", "20"),
                                new Header("Retry-After", "35")),
                        null,
                        12);

        assertThat(decide(answer, 1, POLICY)).isEqualTo(retryIn(Duration.ofSeconds(20)));
    }

    private static DeliveryOutcome decide(
            AttemptResult result, int attemptNumber, RetryPolicy policy) {
        return RetryRules.decide(result, attemptNumber, policy, NOW, NO_SHIFT);
    }

    private static AttemptResult status(int status) {
        return new AttemptResult.Response(status, List.of(), null, 12);
    }

    private static AttemptResult status(int status, String headerName, String headerValue) {
        return new AttemptResult.Response(
                status, List.of(new Header(headerName, headerValue)), null, 12);
    }

    private static DeliveryOutcome retryIn(Duration wait) {
        return new DeliveryOutcome.Retry(wait);
    }
}
