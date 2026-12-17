package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordHasherTests {

    private static final String PASSWORD = "correct horse battery staple";
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    void hashIsArgon2idWithTheCostThatOwaspRecommendsAsTheLeast() {
        assertThat(hasher.encode(PASSWORD)).startsWith("{argon2}$argon2id$v=19$m=19456,t=2,p=1$");
    }

    @Test
    void passwordMatchesItsHashAndNoOtherPasswordDoes() {
        String hash = hasher.encode(PASSWORD);

        assertThat(hasher.matches(PASSWORD, hash)).isTrue();
        assertThat(hasher.matches(PASSWORD + " ", hash)).isFalse();
        assertThat(hasher.matches("Correct horse battery staple", hash)).isFalse();
        assertThat(hash).doesNotContain(PASSWORD);
    }

    /** Each hash has a salt of its own, so equal passwords cannot be told from their hashes. */
    @Test
    void twoHashesOfOnePasswordDiffer() {
        String first = hasher.encode(PASSWORD);
        String second = hasher.encode(PASSWORD);

        assertThat(first).isNotEqualTo(second);
        assertThat(hasher.matches(PASSWORD, first)).isTrue();
        assertThat(hasher.matches(PASSWORD, second)).isTrue();
    }

    /**
     * A letter with an accent can be one character or a letter followed by a combining mark. Which
     * of the two arrives depends on the device.
     */
    @Test
    void passwordIsTheSameInEveryFormThatUnicodeHasForIt() {
        String oneCharacter = "lozinka-čćž-2026";
        String letterAndMark = "lozinka-čćž-2026";
        assertThat(oneCharacter).isNotEqualTo(letterAndMark);

        assertThat(hasher.matches(letterAndMark, hasher.encode(oneCharacter))).isTrue();
        assertThat(hasher.matches(oneCharacter, hasher.encode(letterAndMark))).isTrue();
        assertThat(hasher.matches("lozinka-ccz-2026", hasher.encode(oneCharacter))).isFalse();
    }

    /**
     * The ligature "fi" and the wide letters of East Asian keyboards are forms of plain letters.
     */
    @Test
    void passwordIsTheSameWithLettersInTheirCompatibilityForms() {
        String hash = hasher.encode("office-wifi-2026");

        assertThat(hasher.matches("ofﬁce-wiﬁ-2026", hash)).isTrue();
        assertThat(hasher.matches("ｏｆｆice-wifi-2026", hash)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    void noPasswordMatchesNothing(String password) {
        assertThat(hasher.matches(password, hasher.encode(PASSWORD))).isFalse();
    }

    /** Signing in must not fail differently for such a user than for a wrong password. */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "correct horse battery staple",
                "{noop}correct horse battery staple",
                "{bcrypt}$2a$10$dXJ3SW6G7P50lGmMkkmwe.20cQQubK3.HZWzG3YB1tlRy.fqvM/BG",
                "{argon2}",
                "{argon2}not a hash",
                "$argon2id$v=19$m=19456,t=2,p=1$c29tZXNhbHQ$c29tZWhhc2g"
            })
    void nothingMatchesAHashThatWasNotMadeHere(String hash) {
        assertThat(hasher.matches(PASSWORD, hash)).isFalse();
    }

    @Test
    void hashMadeWithALowerCostStillMatchesAndIsDueForRenewal() {
        String cheaper = PasswordHasher.argon2id(4096, 1).encode(PASSWORD);
        assertThat(cheaper).startsWith("{argon2}$argon2id$v=19$m=4096,t=1,p=1$");

        assertThat(hasher.matches(PASSWORD, cheaper)).isTrue();
        assertThat(hasher.matches("another password", cheaper)).isFalse();
        assertThat(hasher.upgradeEncoding(cheaper)).isTrue();
    }

    @Test
    void hashMadeWithTheCurrentCostIsNotDueForRenewal() {
        assertThat(hasher.upgradeEncoding(hasher.encode(PASSWORD))).isFalse();
    }

    @Test
    void onlySoManyPasswordsAreHashedAtTheSameTime() throws Exception {
        int atOnce = 3;
        int callers = 12;
        AtomicInteger working = new AtomicInteger();
        AtomicInteger mostAtOnce = new AtomicInteger();
        CountDownLatch allAreWorking = new CountDownLatch(atOnce);
        CountDownLatch goOn = new CountDownLatch(1);
        PasswordEncoder slow =
                new PasswordEncoder() {
                    @Override
                    public String encode(CharSequence password) {
                        work();
                        return "hash";
                    }

                    @Override
                    public boolean matches(CharSequence password, String hash) {
                        work();
                        return true;
                    }

                    private void work() {
                        mostAtOnce.accumulateAndGet(working.incrementAndGet(), Math::max);
                        allAreWorking.countDown();
                        try {
                            goOn.await();
                        } catch (InterruptedException e) {
                            throw new AssertionError(e);
                        } finally {
                            working.decrementAndGet();
                        }
                    }
                };
        PasswordHasher limited = new PasswordHasher(slow, atOnce);

        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> calls = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                boolean hashes = i % 2 == 0;
                calls.add(
                        threads.submit(() ->
                                hashes
                                        ? limited.encode(PASSWORD)
                                        : limited.matches(PASSWORD, "hash")));
            }
            try {
                assertThat(allAreWorking.await(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                        .as("as many as there is room for are at work")
                        .isTrue();
                // Time for a caller that is not held back to get to work as well.
                Thread.sleep(200);
                assertThat(working.get()).isEqualTo(atOnce);
            } finally {
                // Also when a check fails: closing the threads waits for every caller.
                goOn.countDown();
            }
            for (Future<?> call : calls) {
                call.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
            }
        }
        assertThat(mostAtOnce.get()).isEqualTo(atOnce);
    }

    @Test
    void roomIsGivenBackWhenHashingFails() throws Exception {
        PasswordEncoder failing =
                new PasswordEncoder() {
                    @Override
                    public String encode(CharSequence password) {
                        throw new IllegalStateException("no hash today");
                    }

                    @Override
                    public boolean matches(CharSequence password, String hash) {
                        throw new IllegalStateException("no check today");
                    }
                };
        PasswordHasher limited = new PasswordHasher(failing, 1);

        // With room for one, the call after a failed one would wait forever otherwise.
        for (int i = 0; i < 2; i++) {
            assertThat(failureOf(() -> limited.encode(PASSWORD))).hasMessage("no hash today");
            assertThat(failureOf(() -> limited.matches(PASSWORD, "hash")))
                    .hasMessage("no check today");
        }
    }

    /**
     * What the call fails with. The call runs on a thread of its own, because a call that waits for
     * room cannot be interrupted: it has to fail the test, not stop it.
     */
    private static Throwable failureOf(Callable<?> call) throws Exception {
        FutureTask<?> task = new FutureTask<>(call);
        Thread.ofVirtual().start(task);
        try {
            task.get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (TimeoutException e) {
            throw new AssertionError("The call still waits for room after " + PATIENCE, e);
        }
        throw new AssertionError("The call did not fail");
    }
}
