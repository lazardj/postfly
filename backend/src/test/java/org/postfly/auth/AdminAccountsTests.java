package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import jakarta.persistence.EntityManager;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postfly.IntegrationTest;
import org.postfly.auth.AdminAccounts.PasswordReset;
import org.postfly.common.InvalidInputException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class AdminAccountsTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String NEW_PASSWORD = "a new password for ana";

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private SessionRepository sessions;

    @Autowired private PasswordEncoder passwords;

    @Autowired private EntityManager entityManager;

    @Test
    void applicationHashesPasswordsWithThePasswordHasher() {
        assertThat(passwords).isInstanceOf(PasswordHasher.class);
    }

    @Test
    void setupIsRequiredUntilThereIsAUser() {
        assertThat(accounts.setupRequired()).isTrue();

        accounts.createFirst(EMAIL, PASSWORD);

        assertThat(accounts.setupRequired()).isFalse();
    }

    @Test
    void firstAdminIsCreatedWithAHashOfThePassword() {
        Optional<User> created = accounts.createFirst(EMAIL, PASSWORD);

        assertThat(created).isPresent();
        entityManager.clear();
        User stored = users.findAll().getFirst();
        assertThat(stored.getId()).isEqualTo(created.get().getId());
        assertThat(stored.getEmail()).isEqualTo(EMAIL);
        assertThat(stored.getRole()).isEqualTo("admin");
        assertThat(stored.getPasswordHash())
                .startsWith("{argon2}$argon2id$")
                .doesNotContain(PASSWORD);
        assertThat(passwords.matches(PASSWORD, stored.getPasswordHash())).isTrue();
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void emailIsStoredInTheFormThatIsCompared() {
        accounts.createFirst("  Ana@Example.TEST ", PASSWORD);

        assertThat(users.findAll()).extracting(User::getEmail).containsExactly(EMAIL);
    }

    @Test
    void secondAdminIsNotCreated() {
        accounts.createFirst(EMAIL, PASSWORD);
        entityManager.flush();

        assertThat(accounts.createFirst("eve@example.test", "the password of eve")).isEmpty();
        assertThat(accounts.createFirst(EMAIL, "the password of eve")).isEmpty();

        entityManager.clear();
        assertThat(users.findAll()).extracting(User::getEmail).containsExactly(EMAIL);
        assertThat(passwords.matches(PASSWORD, users.findAll().getFirst().getPasswordHash()))
                .as("the admin keeps the password")
                .isTrue();
    }

    /** Hashing is made to be expensive. Whoever asks once the admin exists must not cause it. */
    @Test
    void onceTheAdminExistsACallHashesNothing() {
        accounts.createFirst(EMAIL, PASSWORD);
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));

        new AdminAccounts(users, sessions, watched)
                .createFirst("eve@example.test", "the password of eve");

        verify(watched, never()).encode(any());
    }

    @ParameterizedTest
    @CsvSource({
        "ana, correct horse battery staple, email, This is not an email address.",
        "'', correct horse battery staple, email, Enter an email address.",
        "ana@example.test, short, password,"
                + " The password is too short. It needs at least 12 characters.",
        "ana@example.test, '', password, Enter a password."
    })
    void adminIsNotCreatedFromWhatCannotBeUsed(
            String email, String password, String field, String message) {
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));
        AdminAccounts watchedAccounts = new AdminAccounts(users, sessions, watched);

        assertThatThrownBy(() -> watchedAccounts.createFirst(email, password))
                .isInstanceOfSatisfying(
                        InvalidInputException.class,
                        refusal -> assertThat(refusal.field()).isEqualTo(field))
                .hasMessage(message);

        assertThat(users.count()).isZero();
        verify(watched, never()).encode(any());
    }

    @Test
    void resetGivesTheUserTheNewPassword() {
        accounts.createFirst(EMAIL, PASSWORD);

        assertThat(accounts.resetPassword(EMAIL, NEW_PASSWORD)).isEqualTo(PasswordReset.CHANGED);

        entityManager.flush();
        entityManager.clear();
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();
        assertThat(passwords.matches(NEW_PASSWORD, hash)).isTrue();
        assertThat(passwords.matches(PASSWORD, hash)).isFalse();
        assertThat(hash).doesNotContain(NEW_PASSWORD);
    }

    @Test
    void resetFindsTheUserWhateverTheCaseOfTheEmail() {
        accounts.createFirst(EMAIL, PASSWORD);

        assertThat(accounts.resetPassword(" ANA@example.TEST ", NEW_PASSWORD))
                .isEqualTo(PasswordReset.CHANGED);
    }

    @Test
    void resetToThePasswordThatTheUserHasChangesNothing() {
        accounts.createFirst(EMAIL, PASSWORD);
        entityManager.flush();
        entityManager.clear();
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();
        PasswordEncoder watched = mock(PasswordEncoder.class, delegatesTo(passwords));

        assertThat(new AdminAccounts(users, sessions, watched).resetPassword(EMAIL, PASSWORD))
                .isEqualTo(PasswordReset.UNCHANGED);

        entityManager.flush();
        entityManager.clear();
        assertThat(users.findByEmail(EMAIL).orElseThrow().getPasswordHash()).isEqualTo(hash);
        verify(watched, times(1)).matches(PASSWORD, hash);
        verify(watched, never()).encode(any());
    }

    @Test
    void resetOfAUserThatDoesNotExistChangesNothing() {
        accounts.createFirst(EMAIL, PASSWORD);
        entityManager.flush();
        entityManager.clear();
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();

        assertThat(accounts.resetPassword("eve@example.test", NEW_PASSWORD))
                .isEqualTo(PasswordReset.NO_SUCH_USER);

        entityManager.flush();
        entityManager.clear();
        assertThat(users.findAll()).extracting(User::getPasswordHash).containsExactly(hash);
    }

    @Test
    void resetToAPasswordAgainstTheRulesIsRefused() {
        accounts.createFirst(EMAIL, PASSWORD);
        entityManager.flush();
        entityManager.clear();
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();

        assertThatThrownBy(() -> accounts.resetPassword(EMAIL, "short"))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("The password is too short. It needs at least 12 characters.");
        assertThatThrownBy(() -> accounts.resetPassword("ana", NEW_PASSWORD))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("This is not an email address.");

        entityManager.flush();
        entityManager.clear();
        assertThat(users.findByEmail(EMAIL).orElseThrow().getPasswordHash()).isEqualTo(hash);
    }
}
