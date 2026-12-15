package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.postfly.IntegrationTest;
import org.postfly.common.InvalidInputException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class CredentialsTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String CURRENT_COST = "{argon2}$argon2id$v=19$m=19456,t=2,p=1$";

    @Autowired private Credentials credentials;

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private PasswordEncoder passwords;

    @Autowired private EntityManager entityManager;

    private User ana;

    @BeforeEach
    void createTheUser() {
        ana = accounts.createFirst(EMAIL, PASSWORD).orElseThrow();
        entityManager.flush();
        entityManager.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ana@example.test", "Ana@Example.TEST", "  ana@example.test "})
    void addressAndPasswordOfAUserGiveThatUser(String email) {
        assertThat(credentials.check(email, PASSWORD))
                .hasValueSatisfying(user -> assertThat(user.getId()).isEqualTo(ana.getId()));
    }

    @ParameterizedTest
    @CsvSource({
        "ana@example.test, correct horse battery stapl",
        "ana@example.test, Correct horse battery staple",
        "ana@example.test, 'correct horse battery staple '",
        "ana@example.test, x",
        "eve@example.test, correct horse battery staple",
        "ana@example.tes, correct horse battery staple",
    })
    void wrongPasswordOrUnknownAddressGivesNobody(String email, String password) {
        assertThat(credentials.check(email, password)).isEmpty();
    }

    /**
     * Checking a password takes a good part of a second on purpose. If an unknown address were
     * answered without that work, the time of the answer would tell which addresses have an
     * account.
     */
    @Test
    void unknownAddressCostsAsMuchAsAWrongPassword() {
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));
        Credentials watchedCredentials = new Credentials(users, watched, accounts);
        clearInvocations(watched);

        watchedCredentials.check("eve@example.test", "the password of eve");

        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(watched, times(1)).matches(eq("the password of eve"), hash.capture());
        assertThat(hash.getValue())
                .as("a hash that costs what the hash of a user costs")
                .startsWith(CURRENT_COST);
        assertThat(ana.getPasswordHash()).startsWith(CURRENT_COST);

        clearInvocations(watched);
        watchedCredentials.check(EMAIL, "not the password of ana");
        verify(watched, times(1)).matches(any(), any());
    }

    /** Whatever that hash is of, nobody may be able to sign in with it. */
    @Test
    void passwordThatNobodyHasIsRandomAndDifferentAtEveryStart() {
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));

        new Credentials(users, watched, accounts);
        new Credentials(users, watched, accounts);

        ArgumentCaptor<String> made = ArgumentCaptor.forClass(String.class);
        verify(watched, times(2)).encode(made.capture());
        assertThat(made.getAllValues()).allMatch(SessionToken::hasTheForm).doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @CsvSource({
        "'', correct horse battery staple, email, Enter an email address.",
        "'  ', correct horse battery staple, email, Enter an email address.",
        "ana, correct horse battery staple, email, This is not an email address.",
        "ana@example.test, '', password, Enter a password.",
    })
    void missingAddressOrPasswordIsSaidAndNothingIsChecked(
            String email, String password, String field, String message) {
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));
        Credentials watchedCredentials = new Credentials(users, watched, accounts);
        clearInvocations(watched);

        assertThatThrownBy(() -> watchedCredentials.check(email, password))
                .isInstanceOfSatisfying(
                        InvalidInputException.class,
                        refusal -> assertThat(refusal.field()).isEqualTo(field))
                .hasMessage(message);

        verify(watched, never()).matches(any(), any());
    }

    @Test
    void addressOrPasswordThatIsNotThereAtAllIsSaidToo() {
        assertThatThrownBy(() -> credentials.check(null, PASSWORD))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Enter an email address.");
        assertThatThrownBy(() -> credentials.check(EMAIL, null))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Enter a password.");
    }

    /** No password is that long, so there is nothing to hash, however much someone sends. */
    @Test
    void passwordLongerThanAnyPasswordIsNobodysAndIsNotHashed() {
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));
        Credentials watchedCredentials = new Credentials(users, watched, accounts);
        clearInvocations(watched);

        assertThat(watchedCredentials.check(EMAIL, "x".repeat(129))).isEmpty();
        assertThat(watchedCredentials.check("eve@example.test", "x".repeat(100_000))).isEmpty();

        verify(watched, never()).matches(any(), any());
    }

    @Test
    void longestPasswordThereCanBeIsChecked() {
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));
        Credentials watchedCredentials = new Credentials(users, watched, accounts);
        clearInvocations(watched);

        assertThat(watchedCredentials.check(EMAIL, "x".repeat(128))).isEmpty();

        verify(watched, times(1)).matches(any(), any());
    }

    /** A sign-in is the only time that Postfly has the password, so the hash is renewed then. */
    @Test
    void passwordThatWasHashedAtALowerCostIsHashedAgainAtTheSignIn() {
        String cheaper = PasswordHasher.argon2id(4096, 1).encode(PASSWORD);
        setHash(cheaper);

        assertThat(credentials.check(EMAIL, PASSWORD)).isPresent();

        String renewed = storedHash();
        assertThat(renewed).startsWith(CURRENT_COST).isNotEqualTo(cheaper);
        assertThat(passwords.matches(PASSWORD, renewed)).isTrue();
        assertThat(credentials.check(EMAIL, PASSWORD)).isPresent();
    }

    @Test
    void failedSignInRenewsNothing() {
        String cheaper = PasswordHasher.argon2id(4096, 1).encode(PASSWORD);
        setHash(cheaper);

        assertThat(credentials.check(EMAIL, "not the password of ana")).isEmpty();

        assertThat(storedHash()).isEqualTo(cheaper);
    }

    @Test
    void hashOfTheCurrentCostIsLeftAsItIs() {
        String before = storedHash();
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));
        Credentials watchedCredentials = new Credentials(users, watched, accounts);
        clearInvocations(watched);

        assertThat(watchedCredentials.check(EMAIL, PASSWORD)).isPresent();

        assertThat(storedHash()).isEqualTo(before);
        verify(watched, never()).encode(any());
    }

    /**
     * Between the check and the renewal, the password can be reset. The renewal must not bring the
     * old password back.
     */
    @Test
    void hashIsNotRenewedIfTheUserHasAnotherOneByNow() {
        String current = storedHash();

        accounts.renewHash(ana.getId(), "{argon2}the hash that was checked", PASSWORD);

        assertThat(storedHash()).isEqualTo(current);
    }

    @Test
    void renewingTheHashOfAUserWhoIsGoneDoesNothing() {
        accounts.renewHash(java.util.UUID.randomUUID(), "{argon2}a hash", PASSWORD);

        assertThat(users.count()).isEqualTo(1);
    }

    private void setHash(String hash) {
        users.findByEmail(EMAIL).orElseThrow().changePassword(hash);
        entityManager.flush();
        entityManager.clear();
    }

    private String storedHash() {
        entityManager.flush();
        entityManager.clear();
        return users.findByEmail(EMAIL).orElseThrow().getPasswordHash();
    }
}
