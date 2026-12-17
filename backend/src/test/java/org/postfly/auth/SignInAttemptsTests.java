package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.auth.SignInAttempts.Attempt;
import org.postfly.common.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The limit on sign-ins that fail, over time. Each test moves the clock by making a {@link
 * SignInAttempts} that reads another one. Like the application, these tests have no transaction
 * around a call. They commit their rows and clean up afterwards.
 */
@IntegrationTest
class SignInAttemptsTests {

    private static final Instant START = Instant.parse("2026-03-01T10:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final String ADDRESS = "203.0.113.9";
    private static final String EMAIL = "ana@example.test";

    @Autowired private SignInAttemptRepository repository;

    @Autowired private SignInAttempts attemptsOfTheApplication;

    @Autowired private PlatformTransactionManager transactions;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // The numbers

    /** The guide and the messages name these numbers. */
    @Test
    void limitsAreTenFromAnAddressAndTwentyForAnEmailAddressInFifteenMinutes() {
        assertThat(SignInAttempts.PER_ADDRESS).isEqualTo(10);
        assertThat(SignInAttempts.PER_EMAIL).isEqualTo(20);
        assertThat(SignInAttempts.WINDOW).isEqualTo(WINDOW);
    }

    // What is written down

    @Test
    void signInIsWrittenDownBeforeItsPasswordIsChecked() {
        Attempt attempt = at(START).begin(ADDRESS, EMAIL);

        Map<String, Object> row = onlyRow();
        assertThat(row)
                .containsEntry("id", attempt.id())
                .containsEntry("address", ADDRESS)
                .containsEntry("attempted_at", Timestamp.from(START));
        assertThat(attempt.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(attempt.address()).isEqualTo(ADDRESS);
    }

    /** People type other things into the field for the address, a password for one. */
    @Test
    void emailAddressIsStoredAsItsHashAndNotAsItWasTyped() throws Exception {
        at(START).begin(ADDRESS, EMAIL);

        byte[] sha256 =
                MessageDigest.getInstance("SHA-256").digest(EMAIL.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> row = onlyRow();
        assertThat(row).containsEntry("email_hash", HexFormat.of().formatHex(sha256));
        assertThat(row.values()).noneMatch(value -> String.valueOf(value).contains("ana"));
    }

    @Test
    void signInThatFailsStaysWrittenDown() {
        SignInAttempts attempts = at(START);

        attempts.failed(attempts.begin(ADDRESS, EMAIL));

        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void signInThatSucceedsDoesNotCount() {
        SignInAttempts attempts = at(START);

        for (int i = 0; i < 3 * SignInAttempts.PER_EMAIL; i++) {
            attempts.succeeded(attempts.begin(ADDRESS, EMAIL));
        }

        assertThat(rows()).isZero();
    }

    /** Signing in right after typing the password wrong takes nothing back. */
    @Test
    void signInThatSucceedsLeavesTheFailedOnesWrittenDown() {
        fail(START, ADDRESS, EMAIL, 3);

        SignInAttempts attempts = at(START);
        attempts.succeeded(attempts.begin(ADDRESS, EMAIL));

        assertThat(rows()).isEqualTo(3);
    }

    // The limit for an address

    @Test
    void asManySignInsFromOneAddressMayFailAsTheLimitSays() {
        for (int i = 0; i < SignInAttempts.PER_ADDRESS; i++) {
            fail(START, ADDRESS, "someone-" + i + "@example.test", 1);
        }

        assertThat(rows()).isEqualTo(SignInAttempts.PER_ADDRESS);
        assertThat(refusal(START, ADDRESS, "someone-else@example.test")).isNotNull();
    }

    @Test
    void signInOverTheLimitIsRefusedAndToldHowLongToWait() {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);

        ApiException refused = refusal(START, ADDRESS, EMAIL);

        assertThat(refused.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.code()).isEqualTo("too_many_sign_in_attempts");
        assertThat(refused).hasMessage("Too many sign-ins have failed. Try again in 15 minutes.");
        assertThat(refused.details()).isEqualTo(Map.of("retryAfterSeconds", 900L));
        assertThat(refused.headers()).isEqualTo(Map.of("Retry-After", "900"));
    }

    @Test
    void anotherAddressIsNotHeldUp() {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);

        Attempt fromElsewhere = at(START).begin("203.0.113.10", EMAIL);

        assertThat(fromElsewhere).isNotNull();
    }

    /**
     * Otherwise the limit would limit nothing over IPv6, where one sender has more addresses than
     * anyone could count.
     */
    @Test
    void addressesOfOneIpv6NetworkCountAsOneSender() {
        for (int i = 0; i < SignInAttempts.PER_ADDRESS; i++) {
            fail(START, "2001:db8:1:2::" + (i + 1), EMAIL, 1);
        }

        assertThat(refusal(START, "2001:db8:1:2:ffff::1", "bo@example.test")).isNotNull();
        assertThat(at(START).begin("2001:db8:1:3::1", "bo@example.test")).isNotNull();
        assertThat(jdbc.sql("SELECT DISTINCT address FROM sign_in_attempts").query().listOfRows())
                .extracting(row -> row.get("address"))
                .containsExactlyInAnyOrder("2001:db8:1:2:0:0:0:0/64", "2001:db8:1:3:0:0:0:0/64");
    }

    // The limit for an email address

    @Test
    void asManySignInsForOneEmailAddressMayFailAsTheLimitSaysFromWherever() {
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(START, "198.51.100." + i, EMAIL, 1);
        }

        ApiException refused = refusal(START, "203.0.113.200", EMAIL);

        assertThat(refused.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.code()).isEqualTo("too_many_sign_in_attempts");
        assertThat(refused.headers()).isEqualTo(Map.of("Retry-After", "900"));
        assertThat(rows()).isEqualTo(SignInAttempts.PER_EMAIL);
    }

    @Test
    void anotherEmailAddressIsNotHeldUp() {
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(START, "198.51.100." + i, EMAIL, 1);
        }

        Attempt forSomeoneElse = at(START).begin("203.0.113.200", "bo@example.test");

        assertThat(forSomeoneElse).isNotNull();
    }

    /**
     * Whoever has one address to send from is stopped by the limit of that address, before the
     * email address is closed to everyone else.
     */
    @Test
    void oneAddressAloneCannotKeepEveryoneElseOut() {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);
        assertThat(refusal(START, ADDRESS, EMAIL)).isNotNull();

        Attempt ofTheAdmin = at(START).begin("198.51.100.7", EMAIL);

        assertThat(ofTheAdmin).isNotNull();
        assertThat(SignInAttempts.PER_ADDRESS).isLessThan(SignInAttempts.PER_EMAIL);
    }

    /**
     * Sign-ins that arrive at the same moment are all written down before the first of them is
     * refused and taken back. For that moment an address has more attempts in the table than it may
     * make. They close the address, and they must not close the email address to everyone else, or
     * whoever sends enough of them at once keeps the admin out for as long as it goes on.
     */
    @Test
    void oneAddressAloneCannotKeepEveryoneElseOutWithManySignInsAtTheSameMomentEither() {
        for (int i = 0; i < 3 * SignInAttempts.PER_EMAIL; i++) {
            store(ADDRESS, EMAIL, START);
        }

        Attempt ofTheAdmin = at(START).begin("198.51.100.7", EMAIL);

        assertThat(ofTheAdmin.lastForEmail()).isFalse();
        assertThat(refusal(START, ADDRESS, EMAIL)).as("the address itself is closed").isNotNull();
    }

    /** Fifteen from an address that may make ten count as ten: 10 + 9 + 1 are 20, the limit. */
    @Test
    void addressWithMoreAttemptsThanItMayMakeCountsForThatManyTowardsTheEmailAddress() {
        for (int i = 0; i < SignInAttempts.PER_ADDRESS + 5; i++) {
            store(ADDRESS, EMAIL, START);
        }
        for (int i = 0; i < SignInAttempts.PER_EMAIL - SignInAttempts.PER_ADDRESS - 1; i++) {
            store("198.51.100.7", EMAIL, START);
        }

        Attempt twentieth = at(START).begin("192.0.2.1", EMAIL);
        ApiException refused = refusal(START, "192.0.2.2", EMAIL);

        assertThat(twentieth.lastForEmail()).isTrue();
        assertThat(refused.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    // Being refused

    /** Otherwise asking again would keep a sender out for good. */
    @Test
    void signInThatIsRefusedDoesNotCount() {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);

        for (int i = 0; i < 5; i++) {
            refusal(START.plusSeconds(60 * i), ADDRESS, EMAIL);
        }

        assertThat(rows()).isEqualTo(SignInAttempts.PER_ADDRESS);
        assertThat(at(START.plus(WINDOW)).begin(ADDRESS, EMAIL)).isNotNull();
    }

    @Test
    void signInThatIsRefusedForItsEmailAddressDoesNotCountForItsAddressEither() {
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(START, "198.51.100." + i, EMAIL, 1);
        }

        for (int i = 0; i < 2 * SignInAttempts.PER_ADDRESS; i++) {
            refusal(START, ADDRESS, EMAIL);
        }

        assertThat(at(START).begin(ADDRESS, "bo@example.test")).isNotNull();
    }

    // Over time

    @ParameterizedTest
    @CsvSource({"PT14M59S, 1", "PT14M59.999S, 1", "PT14M, 60", "PT1S, 899", "PT0.001S, 900"})
    void failedSignInCountsForFifteenMinutes(Duration later, long secondsToWait) {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);

        ApiException refused = refusal(START.plus(later), ADDRESS, EMAIL);

        assertThat(refused.details()).isEqualTo(Map.of("retryAfterSeconds", secondsToWait));
        assertThat(refused.headers())
                .isEqualTo(Map.of("Retry-After", String.valueOf(secondsToWait)));
    }

    @ParameterizedTest
    @CsvSource({"PT15M", "PT15M0.001S", "PT16M", "PT24H"})
    void afterFifteenMinutesItCountsNoMore(Duration later) {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);

        Attempt attempt = at(START.plus(later)).begin(ADDRESS, EMAIL);

        assertThat(attempt).isNotNull();
    }

    /** The wait is told in whole minutes, and never as less than it is. */
    @ParameterizedTest
    @CsvSource({
        "PT0S, 15 minutes",
        "PT1S, 15 minutes",
        "PT1M, 14 minutes",
        "PT1M1S, 14 minutes",
        "PT13M, 2 minutes",
        "PT13M59S, 2 minutes",
        "PT14M, 1 minute",
        "PT14M59.5S, 1 minute",
    })
    void messageSaysHowManyMinutesToWait(Duration later, String wait) {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS);

        ApiException refused = refusal(START.plus(later), ADDRESS, EMAIL);

        assertThat(refused).hasMessage("Too many sign-ins have failed. Try again in " + wait + ".");
    }

    /** Each failed sign-in grows old by itself, and makes room for one more when it has. */
    @Test
    void oneSignInBecomesFreeWhenTheEarliestFailureIsOldEnough() {
        for (int i = 0; i < SignInAttempts.PER_ADDRESS; i++) {
            fail(START.plus(Duration.ofMinutes(i)), ADDRESS, EMAIL, 1);
        }

        ApiException early = refusal(START.plus(Duration.ofMinutes(10)), ADDRESS, EMAIL);
        Instant whenTheFirstIsOld = START.plus(WINDOW);
        fail(whenTheFirstIsOld, ADDRESS, EMAIL, 1);
        ApiException again = refusal(whenTheFirstIsOld, ADDRESS, EMAIL);

        assertThat(early.details())
                .as("the first failure counts for 5 minutes more")
                .isEqualTo(Map.of("retryAfterSeconds", 300L));
        assertThat(again.details())
                .as("then the second one does, for 1 minute more")
                .isEqualTo(Map.of("retryAfterSeconds", 60L));
    }

    @Test
    void oneSignInForAnEmailAddressBecomesFreeWhenItsEarliestFailureIsOldEnough() {
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(START.plusSeconds(30L * i), "198.51.100." + i, EMAIL, 1);
        }

        ApiException refused = refusal(START.plus(Duration.ofMinutes(10)), ADDRESS, EMAIL);

        assertThat(refused.details())
                .as("the first failure counts for 5 minutes more, the last for nearly 15")
                .isEqualTo(Map.of("retryAfterSeconds", 300L));
    }

    @Test
    void whenBothLimitsAreReachedTheLongerWaitIsTold() {
        fail(START, ADDRESS, "bo@example.test", SignInAttempts.PER_ADDRESS);
        Instant fiveMinutesLater = START.plus(Duration.ofMinutes(5));
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(fiveMinutesLater, "198.51.100." + i, EMAIL, 1);
        }

        ApiException refused = refusal(START.plus(Duration.ofMinutes(6)), ADDRESS, EMAIL);

        assertThat(refused.details())
                .as("9 minutes for the address, 14 for the email address")
                .isEqualTo(Map.of("retryAfterSeconds", 14 * 60L));
    }

    @Test
    void whenBothLimitsAreReachedTheLongerWaitIsToldAlsoIfItIsTheOneOfTheAddress() {
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(START, "198.51.100." + i, EMAIL, 1);
        }
        Instant fiveMinutesLater = START.plus(Duration.ofMinutes(5));
        fail(fiveMinutesLater, ADDRESS, "bo@example.test", SignInAttempts.PER_ADDRESS);

        ApiException refused = refusal(START.plus(Duration.ofMinutes(6)), ADDRESS, EMAIL);

        assertThat(refused.details())
                .as("9 minutes for the email address, 14 for the address")
                .isEqualTo(Map.of("retryAfterSeconds", 14 * 60L));
    }

    /** A limit that was not reached has no say in how long to wait. */
    @Test
    void waitIsTheOneOfTheEmailAddressWhenOnlyItsLimitIsReached() {
        Instant fiveMinutesLater = START.plus(Duration.ofMinutes(5));
        for (int i = 0; i < SignInAttempts.PER_EMAIL; i++) {
            fail(fiveMinutesLater, "198.51.100." + i, EMAIL, 1);
        }
        fail(START.plus(Duration.ofMinutes(10)), ADDRESS, "bo@example.test", 3);

        ApiException refused = refusal(START.plus(Duration.ofMinutes(11)), ADDRESS, EMAIL);

        assertThat(refused.details())
                .as("9 minutes for the email address. The address has sign-ins left.")
                .isEqualTo(Map.of("retryAfterSeconds", 9 * 60L));
    }

    @Test
    void waitIsTheOneOfTheAddressWhenOnlyItsLimitIsReached() {
        fail(START.plus(Duration.ofMinutes(5)), ADDRESS, "bo@example.test", 10);
        fail(START.plus(Duration.ofMinutes(10)), "198.51.100.7", EMAIL, 3);

        ApiException refused = refusal(START.plus(Duration.ofMinutes(11)), ADDRESS, EMAIL);

        assertThat(refused.details())
                .as("9 minutes for the address. The email address has sign-ins left.")
                .isEqualTo(Map.of("retryAfterSeconds", 9 * 60L));
    }

    /** Otherwise the table would grow for as long as someone keeps trying. */
    @Test
    void attemptsThatCountNoMoreAreDeletedAtTheNextSignIn() {
        fail(START, ADDRESS, EMAIL, 4);
        fail(START.plus(Duration.ofMinutes(1)), "198.51.100.7", "bo@example.test", 1);

        at(START.plus(WINDOW)).begin("192.0.2.1", "cy@example.test");

        assertThat(jdbc.sql("SELECT address FROM sign_in_attempts").query(String.class).list())
                .containsExactlyInAnyOrder("198.51.100.7", "192.0.2.1");
    }

    // The statements, each by itself

    /** An attempt made at the given time itself is not one made after it. */
    @Test
    void attemptsAreCountedFromAfterTheGivenTimeOnly() {
        store(ADDRESS, EMAIL, START.minusSeconds(1));
        store(ADDRESS, EMAIL, START);
        store(ADDRESS, EMAIL, START.plusMillis(1));
        store(ADDRESS, "bo@example.test", START.plusSeconds(5));
        store("198.51.100.7", EMAIL, START.plusSeconds(5));

        long fromTheAddress = repository.countByAddressAndAttemptedAtAfter(ADDRESS, START);
        long forTheEmailAddress = repository.countForEmail(SignInAttempts.hash(EMAIL), START, 10);

        assertThat(fromTheAddress).isEqualTo(2);
        assertThat(forTheEmailAddress).isEqualTo(2);
    }

    @Test
    void attemptsForAnEmailAddressCountWithNoMoreThanTheGivenNumberFromOneAddress() {
        for (int i = 1; i <= 5; i++) {
            store(ADDRESS, EMAIL, START.plusSeconds(i));
        }
        store(ADDRESS, EMAIL, START.minusSeconds(1));
        store("198.51.100.7", EMAIL, START.plusSeconds(1));
        store("198.51.100.7", EMAIL, START.plusSeconds(2));
        store("198.51.100.8", "bo@example.test", START.plusSeconds(2));
        String email = SignInAttempts.hash(EMAIL);

        assertThat(repository.countForEmail(email, START, 1)).isEqualTo(1 + 1);
        assertThat(repository.countForEmail(email, START, 3)).isEqualTo(3 + 2);
        assertThat(repository.countForEmail(email, START, 5)).isEqualTo(5 + 2);
        assertThat(repository.countForEmail(email, START, 100)).isEqualTo(5 + 2);
    }

    @Test
    void emailAddressWithoutAnAttemptHasNoneThatCount() {
        store(ADDRESS, EMAIL, START.plusSeconds(1));

        assertThat(repository.countForEmail(SignInAttempts.hash("cy@example.test"), START, 10))
                .isZero();
    }

    @Test
    void earliestAttemptIsLookedForAmongThoseAfterTheGivenTimeOnly() {
        store(ADDRESS, EMAIL, START.minusSeconds(1));
        store(ADDRESS, EMAIL, START);
        store(ADDRESS, EMAIL, START.plusSeconds(7));
        store(ADDRESS, EMAIL, START.plusSeconds(9));
        store("198.51.100.7", "bo@example.test", START.plusSeconds(3));

        assertThat(repository.earliestFromAddress(ADDRESS, START)).contains(START.plusSeconds(7));
        assertThat(repository.earliestForEmail(SignInAttempts.hash(EMAIL), START))
                .contains(START.plusSeconds(7));
    }

    @Test
    void senderWithoutAnAttemptHasNoEarliestOne() {
        store(ADDRESS, EMAIL, START.plusSeconds(7));

        assertThat(repository.earliestFromAddress("192.0.2.1", START)).isEmpty();
        assertThat(repository.earliestForEmail(SignInAttempts.hash("cy@example.test"), START))
                .isEmpty();
    }

    // The log. Each of these tests captures its own output, so that it sees no line of another.

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysOnceThatAnAddressHasUsedUpItsSignIns(CapturedOutput output) {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS - 1);
        assertThat(output.getOut()).doesNotContain("have failed within");

        fail(START, ADDRESS, EMAIL, 1);
        refusal(START, ADDRESS, EMAIL);
        refusal(START, ADDRESS, EMAIL);

        assertThat(output.getOut())
                .containsOnlyOnce(
                        "10 sign-ins from 203.0.113.9 have failed within 15 minutes. Sign-ins from"
                                + " there are refused until the earliest of them is that old.")
                .doesNotContain("for one email address")
                .doesNotContain("ana@");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysOnceThatAnEmailAddressHasUsedUpItsSignInsAndDoesNotNameIt(CapturedOutput output) {
        for (int i = 0; i < SignInAttempts.PER_EMAIL - 1; i++) {
            fail(START, "198.51.100." + i, EMAIL, 1);
        }
        assertThat(output.getOut()).doesNotContain("have failed within");

        fail(START, "198.51.100.99", EMAIL, 1);
        refusal(START, "198.51.100.100", EMAIL);

        assertThat(output.getOut())
                .containsOnlyOnce(
                        "20 sign-ins for one email address have failed within 15 minutes."
                                + " Sign-ins for it are refused until the earliest of them is"
                                + " that old.")
                .doesNotContain("sign-ins from")
                .doesNotContain("ana@")
                .doesNotContain("198.51.100");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysNothingWhenTheLastSignInThatASenderHasSucceeds(CapturedOutput output) {
        fail(START, ADDRESS, EMAIL, SignInAttempts.PER_ADDRESS - 1);

        SignInAttempts attempts = at(START);
        attempts.succeeded(attempts.begin(ADDRESS, EMAIL));

        assertThat(output.getOut()).doesNotContain("have failed within");
    }

    // At the same moment

    /**
     * Counting first and writing down afterwards would let all of these through: each would find
     * nothing written down yet.
     */
    @Test
    void signInsAtTheSameMomentDoNotGetPastTheLimit() throws Exception {
        int senders = 4 * SignInAttempts.PER_ADDRESS;
        SignInAttempts attempts = at(START);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(senders)) {
            for (int i = 0; i < senders; i++) {
                results.add(
                        executor.submit(() -> {
                            go.await();
                            try {
                                attempts.begin(ADDRESS, EMAIL);
                                return true;
                            } catch (ApiException refused) {
                                return false;
                            }
                        }));
            }
            go.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        }

        long wentOn = 0;
        for (Future<Boolean> result : results) {
            if (result.get()) {
                wentOn++;
            }
        }
        assertThat(wentOn).isLessThanOrEqualTo(SignInAttempts.PER_ADDRESS);
        assertThat(rows()).as("only those that went on stay written down").isEqualTo(wentOn);
    }

    /** In a transaction of its caller, the attempt would be hidden from every other request. */
    @Test
    void attemptIsInTheDatabaseAtOnceAlsoWhenWhoeverCallsHasATransaction() {
        new TransactionTemplate(transactions)
                .executeWithoutResult(transaction -> {
                    attemptsOfTheApplication.begin(ADDRESS, EMAIL);
                    transaction.setRollbackOnly();
                });

        assertThat(rows()).as("it was no part of the transaction that was undone").isEqualTo(1);
    }

    @Test
    void attemptIsTakenBackAtOnceAlsoWhenWhoeverCallsHasATransaction() {
        Attempt attempt = attemptsOfTheApplication.begin(ADDRESS, EMAIL);

        new TransactionTemplate(transactions)
                .executeWithoutResult(transaction -> {
                    attemptsOfTheApplication.succeeded(attempt);
                    transaction.setRollbackOnly();
                });

        assertThat(rows()).isZero();
    }

    // Helpers

    private SignInAttempts at(Instant time) {
        return new SignInAttempts(repository, Clock.fixed(time, ZoneOffset.UTC));
    }

    /** Sign-ins that go on to have their password checked, and fail. */
    private void fail(Instant time, String address, String email, int times) {
        SignInAttempts attempts = at(time);
        for (int i = 0; i < times; i++) {
            attempts.failed(attempts.begin(address, email));
        }
    }

    /** An attempt as the table holds it, put there without the service. */
    private void store(String address, String email, Instant time) {
        repository.saveAndFlush(new SignInAttempt(address, SignInAttempts.hash(email), time));
    }

    private ApiException refusal(Instant time, String address, String email) {
        ApiException refused =
                catchThrowableOfType(ApiException.class, () -> at(time).begin(address, email));
        assertThat(refused).as("the sign-in is refused").isNotNull();
        return refused;
    }

    private long rows() {
        return jdbc.sql("SELECT count(*) FROM sign_in_attempts").query(Long.class).single();
    }

    private Map<String, Object> onlyRow() {
        return jdbc.sql("SELECT * FROM sign_in_attempts").query().singleRow();
    }
}
