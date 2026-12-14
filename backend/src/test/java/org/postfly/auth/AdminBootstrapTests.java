package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postfly.IntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/** What a start of Postfly does to the admin account, for each thing the environment can say. */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class AdminBootstrapTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String OLD_PASSWORD = "the password from before";
    private static final String REMOVE_IT =
            "Remove POSTFLY_ADMIN_PASSWORD_RESET from the settings now: it is meant for one start,"
                    + " and while it stays, every start sets this password again.";

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private PasswordEncoder passwords;

    @Autowired private EntityManager entityManager;

    @Test
    void applicationOfTheTestsNamesNoAccount() {
        assertThat(users.count()).as("so every test here starts without a user").isZero();
    }

    /** Until someone creates the account in the web UI, anyone who reaches the instance can. */
    @Test
    void withoutSettingsNothingIsCreatedAndTheLogWarnsThatTheInstanceCanBeClaimed(
            CapturedOutput output) {
        start(new AdminSettings(null, null, false));

        assertThat(users.count()).isZero();
        assertThat(output.getAll())
                .contains(
                        "WARN",
                        "Postfly has no admin account yet. Whoever reaches this instance first"
                                + " can create the account, and owns the instance from then on. If"
                                + " others can reach it, set POSTFLY_ADMIN_EMAIL and"
                                + " POSTFLY_ADMIN_PASSWORD and start again: the account is then"
                                + " yours before anyone is answered.");
    }

    @Test
    void withoutSettingsNothingIsSaidOnceAUserExists(CapturedOutput output) {
        accounts.createFirst(EMAIL, PASSWORD);

        start(new AdminSettings(null, null, false));

        assertThat(users.count()).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("no admin account", "POSTFLY_ADMIN");
    }

    @Test
    void adminIsCreatedIfThereIsNoUserYet(CapturedOutput output) {
        start(new AdminSettings(EMAIL, PASSWORD, false));

        assertThat(passwordOf(EMAIL)).matches(hash -> passwords.matches(PASSWORD, hash));
        assertThat(users.count()).isEqualTo(1);
        assertThat(output.getAll())
                .contains(
                        "The admin account was created from POSTFLY_ADMIN_EMAIL and"
                                + " POSTFLY_ADMIN_PASSWORD.")
                .doesNotContain("POSTFLY_ADMIN_PASSWORD_RESET");
    }

    @Test
    void settingsDoNothingOnceAUserExists(CapturedOutput output) {
        accounts.createFirst(EMAIL, OLD_PASSWORD);
        String hash = passwordOf(EMAIL);

        start(new AdminSettings(EMAIL, PASSWORD, false));
        start(new AdminSettings("eve@example.test", PASSWORD, false));

        assertThat(users.findAll()).extracting(User::getEmail).containsExactly(EMAIL);
        assertThat(passwordOf(EMAIL)).as("the admin keeps the password").isEqualTo(hash);
        assertThat(output.getAll()).doesNotContain("POSTFLY_ADMIN");
    }

    @Test
    void resetGivesTheAdminThePasswordOfTheEnvironment(CapturedOutput output) {
        accounts.createFirst(EMAIL, OLD_PASSWORD);

        start(new AdminSettings(EMAIL, PASSWORD, true));

        String hash = passwordOf(EMAIL);
        assertThat(passwords.matches(PASSWORD, hash)).isTrue();
        assertThat(passwords.matches(OLD_PASSWORD, hash)).isFalse();
        assertThat(output.getAll())
                .contains(
                        "WARN",
                        "POSTFLY_ADMIN_PASSWORD_RESET is true. The admin now has the password in"
                                + " POSTFLY_ADMIN_PASSWORD. "
                                + REMOVE_IT)
                .doesNotContain("was created");
    }

    @Test
    void resetThatWasLeftInTheSettingsChangesNothingAndSaysSo(CapturedOutput output) {
        accounts.createFirst(EMAIL, PASSWORD);
        String hash = passwordOf(EMAIL);

        start(new AdminSettings(EMAIL, PASSWORD, true));

        assertThat(passwordOf(EMAIL)).isEqualTo(hash);
        assertThat(output.getAll())
                .contains(
                        "WARN",
                        "POSTFLY_ADMIN_PASSWORD_RESET is true. The admin had the password in"
                                + " POSTFLY_ADMIN_PASSWORD already, so nothing was changed. "
                                + REMOVE_IT);
    }

    @Test
    void resetOnANewInstanceCreatesTheAdmin(CapturedOutput output) {
        start(new AdminSettings(EMAIL, PASSWORD, true));

        assertThat(passwordOf(EMAIL)).matches(hash -> passwords.matches(PASSWORD, hash));
        assertThat(output.getAll())
                .contains(
                        "The admin account was created from POSTFLY_ADMIN_EMAIL and"
                                + " POSTFLY_ADMIN_PASSWORD.",
                        "POSTFLY_ADMIN_PASSWORD_RESET is true. The account is new, so there was"
                                + " nothing to reset. "
                                + REMOVE_IT);
    }

    @Test
    void resetOfAUserThatDoesNotExistStopsTheStart() {
        accounts.createFirst(EMAIL, OLD_PASSWORD);
        String hash = passwordOf(EMAIL);
        AdminBootstrap bootstrap =
                new AdminBootstrap(accounts, new AdminSettings("eve@example.test", PASSWORD, true));

        assertThatThrownBy(bootstrap::afterSingletonsInstantiated)
                .isInstanceOfSatisfying(
                        InvalidAdminSettingException.class,
                        failure ->
                                assertThat(failure.action())
                                        .isEqualTo(
                                                "Set POSTFLY_ADMIN_EMAIL to the email address that"
                                                        + " the admin signs in with. This statement"
                                                        + " shows it, run in Postfly's database:"
                                                        + " SELECT email FROM users. Or remove"
                                                        + " POSTFLY_ADMIN_PASSWORD_RESET."))
                .hasMessage(
                        "POSTFLY_ADMIN_PASSWORD_RESET is true, but no user has the email address"
                                + " in POSTFLY_ADMIN_EMAIL.");

        assertThat(users.findAll()).extracting(User::getEmail).containsExactly(EMAIL);
        assertThat(passwordOf(EMAIL)).isEqualTo(hash);
    }

    @Test
    void logNeverShowsAPasswordOrTheEmail(CapturedOutput output) {
        start(new AdminSettings(EMAIL, OLD_PASSWORD, true));
        start(new AdminSettings(EMAIL, PASSWORD, true));
        start(new AdminSettings(EMAIL, PASSWORD, true));
        start(new AdminSettings(EMAIL, PASSWORD, false));
        assertThatCode(() ->
                        start(new AdminSettings("eve@example.test", "the password of eve", true)))
                .isInstanceOf(InvalidAdminSettingException.class);

        assertThat(output.getAll())
                .contains("POSTFLY_ADMIN_PASSWORD_RESET is true")
                .doesNotContain(PASSWORD, OLD_PASSWORD, "the password of eve", EMAIL, "eve@");
    }

    private void start(AdminSettings settings) {
        new AdminBootstrap(accounts, settings).afterSingletonsInstantiated();
    }

    /** The hash of the user's password as the database has it. */
    private String passwordOf(String email) {
        entityManager.flush();
        entityManager.clear();
        return users.findByEmail(email).orElseThrow().getPasswordHash();
    }
}
