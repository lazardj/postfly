package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What happens when several database sessions try to create the first admin at once. These tests
 * commit their rows and clean up afterwards.
 */
@IntegrationTest
class FirstAdminRaceTests {

    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final String PASSWORD = "correct horse battery staple";
    private static final String HASH = "{argon2}not a real hash";

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private SessionRepository sessions;

    @Autowired private PasswordEncoder passwords;

    @Autowired private TransactionTemplate transaction;

    @Autowired private TestData data;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void onlyOneOfManyThatTryAtTheSameMomentCreatesTheAdmin() throws Exception {
        int callers = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<Optional<User>> results = new ArrayList<>();

        try (ExecutorService sessions = Executors.newFixedThreadPool(callers)) {
            List<Future<Optional<User>>> calls = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                String email = "admin" + i + "@example.test";
                calls.add(
                        sessions.submit(() -> {
                            start.await();
                            return accounts.createFirst(email, PASSWORD);
                        }));
            }
            start.countDown();
            for (Future<Optional<User>> call : calls) {
                results.add(call.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
            }
        }

        List<User> created = results.stream().flatMap(Optional::stream).toList();
        assertThat(created).hasSize(1);
        assertThat(users.findAll())
                .extracting(User::getEmail)
                .containsExactly(created.getFirst().getEmail());
    }

    /**
     * The same, with every caller held at the hashing until all of them are there. Each of them has
     * then seen that there is no user yet, which is the moment that matters.
     */
    @Test
    void onlyOneCreatesTheAdminAlthoughAllOfThemSawThatThereIsNone() throws Exception {
        int callers = 6;
        CyclicBarrier allAreHashing = new CyclicBarrier(callers);
        PasswordEncoder heldBack =
                new PasswordEncoder() {
                    @Override
                    public String encode(CharSequence password) {
                        try {
                            allAreHashing.await(2, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            // Not all of them came. The test still says whether one admin exists.
                        }
                        return HASH;
                    }

                    @Override
                    public boolean matches(CharSequence password, String hash) {
                        return passwords.matches(password, hash);
                    }
                };
        AdminAccounts racing = new AdminAccounts(users, sessions, heldBack);
        List<Optional<User>> results = new ArrayList<>();

        try (ExecutorService sessions = Executors.newFixedThreadPool(callers)) {
            List<Future<Optional<User>>> calls = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                String email = "admin" + i + "@example.test";
                // The transaction that the application puts around the call.
                calls.add(
                        sessions.submit(() ->
                                transaction.execute(
                                        status -> racing.createFirst(email, PASSWORD))));
            }
            for (Future<Optional<User>> call : calls) {
                results.add(call.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
            }
        }

        assertThat(allAreHashing.isBroken())
                .as("every caller got as far as the hashing before one of them went on")
                .isFalse();
        assertThat(results.stream().flatMap(Optional::stream)).hasSize(1);
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void noOtherSessionCreatesAUserWhileTheUsersAreLocked() throws Exception {
        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            Future<User> creation =
                    transaction.execute(status -> {
                        users.lockAgainstChanges();
                        Future<User> started =
                                otherSession.submit(() ->
                                        users.saveAndFlush(new User("eve@example.test", HASH)));
                        data.awaitThatItWaits(started);
                        assertThat(users.count()).isZero();
                        return started;
                    });

            assertThat(creation.get(PATIENCE.toSeconds(), TimeUnit.SECONDS).getEmail())
                    .as("the other session goes ahead once the lock is gone")
                    .isEqualTo("eve@example.test");
        }
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void secondSessionThatLocksTheUsersWaitsForTheFirst() throws Exception {
        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            Future<Long> counted =
                    transaction.execute(status -> {
                        users.lockAgainstChanges();
                        Future<Long> started =
                                otherSession.submit(() ->
                                        transaction.execute(other -> {
                                            users.lockAgainstChanges();
                                            return users.count();
                                        }));
                        data.awaitThatItWaits(started);
                        users.saveAndFlush(new User("ana@example.test", HASH));
                        return started;
                    });

            assertThat(counted.get(PATIENCE.toSeconds(), TimeUnit.SECONDS))
                    .as("the second session counts the user that the first one created")
                    .isEqualTo(1);
        }
    }

    /** Signing in reads a user. It must not wait for someone who is setting Postfly up. */
    @Test
    void usersCanBeReadWhileTheyAreLocked() {
        users.saveAndFlush(new User("ana@example.test", HASH));

        try (ExecutorService otherSession = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                users.lockAgainstChanges();
                Future<Optional<User>> read =
                        otherSession.submit(() -> users.findByEmail("ana@example.test"));
                try {
                    // Without waiting for this transaction to end.
                    assertThat(read.get(PATIENCE.toSeconds(), TimeUnit.SECONDS)).isPresent();
                } catch (Exception e) {
                    throw new AssertionError("The read did not go through", e);
                }
            });
        }
    }
}
