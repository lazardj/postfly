package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.TestData;
import org.postfly.auth.AdminAccounts.PasswordReset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;

/** The admin account at a real start of Postfly. */
@IntegrationTest
class AdminBootstrapStartTests {

    private static final String EMAIL = "ana@example.test";

    /** Spring would change this password, if it read it the way it reads other settings. */
    private static final String PASSWORD = "pa${nope}ss #{1+1} 'single' \"double\" \\ $";

    @Autowired private JdbcConnectionDetails database;

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private PasswordEncoder passwords;

    @Autowired private TestData data;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    /**
     * A second Postfly is started on the database of the tests. When its web server has begun to
     * listen, the admin must be there: otherwise whoever reaches a new instance first could still
     * claim it, although its owner named the admin in the environment.
     */
    @Test
    void adminOfTheEnvironmentExistsBeforeTheFirstRequestIsTaken() {
        AtomicReference<List<String>> usersWhenTheServerBeganToListen = new AtomicReference<>();
        ApplicationListener<WebServerInitializedEvent> look =
                event ->
                        usersWhenTheServerBeganToListen.set(
                                event.getApplicationContext()
                                        .getBean(JdbcClient.class)
                                        .sql("SELECT email FROM users")
                                        .query(String.class)
                                        .list());
        Map<String, Object> settings = settingsOfASecondPostfly();
        settings.put("POSTFLY_ADMIN_EMAIL", "Ana@Example.test");
        settings.put("POSTFLY_ADMIN_PASSWORD", PASSWORD);

        try (ConfigurableApplicationContext second =
                new SpringApplicationBuilder(PostflyApplication.class)
                        .properties(settings)
                        .listeners(look)
                        .run()) {
            assertThat(second.isRunning()).isTrue();
        }

        assertThat(usersWhenTheServerBeganToListen.get()).containsExactly(EMAIL);
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();
        assertThat(passwords.matches(PASSWORD, hash))
                .as("the password is the one of the environment, character for character")
                .isTrue();
    }

    /** The way back in after a forgotten password, as the documentation describes it. */
    @Test
    void startWithTheResetSettingGivesTheAdminThePasswordOfTheEnvironment() {
        String forgotten = "the password that was forgotten";
        accounts.createFirst(EMAIL, forgotten).orElseThrow();
        Map<String, Object> settings = settingsOfASecondPostfly();
        settings.put("POSTFLY_ADMIN_EMAIL", EMAIL);
        settings.put("POSTFLY_ADMIN_PASSWORD", PASSWORD);
        settings.put("POSTFLY_ADMIN_PASSWORD_RESET", "true");

        try (ConfigurableApplicationContext second =
                new SpringApplicationBuilder(PostflyApplication.class).properties(settings).run()) {
            assertThat(second.isRunning()).isTrue();
        }

        assertThat(users.findAll()).hasSize(1);
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();
        assertThat(passwords.matches(PASSWORD, hash)).isTrue();
        assertThat(passwords.matches(forgotten, hash)).isFalse();
    }

    /** Without the reset setting, the variables do nothing once there is a user. */
    @Test
    void startWithoutTheResetSettingLeavesThePasswordOfTheAdminAlone() {
        String current = "the password of the admin";
        accounts.createFirst(EMAIL, current).orElseThrow();
        Map<String, Object> settings = settingsOfASecondPostfly();
        settings.put("POSTFLY_ADMIN_EMAIL", EMAIL);
        settings.put("POSTFLY_ADMIN_PASSWORD", PASSWORD);

        try (ConfigurableApplicationContext second =
                new SpringApplicationBuilder(PostflyApplication.class).properties(settings).run()) {
            assertThat(second.isRunning()).isTrue();
        }

        assertThat(users.findAll()).hasSize(1);
        String hash = users.findByEmail(EMAIL).orElseThrow().getPasswordHash();
        assertThat(passwords.matches(current, hash)).isTrue();
    }

    /** A second Postfly on the database of the tests, which sends nothing and picks its port. */
    private Map<String, Object> settingsOfASecondPostfly() {
        Map<String, Object> settings = new HashMap<>();
        // By the names of the environment: application.yml wins over other names here.
        settings.put("POSTFLY_DATABASE_URL", database.getJdbcUrl());
        settings.put("POSTFLY_DATABASE_USERNAME", database.getUsername());
        settings.put("POSTFLY_DATABASE_PASSWORD", database.getPassword());
        settings.put("POSTFLY_WORKER_ENABLED", "false");
        settings.put("spring.web.resources.static-locations", "classpath:/ui-fixture/");
        settings.put("server.port", "0");
        return settings;
    }

    @Test
    void settingsThatDoNotFitTogetherStopTheStart() {
        new ApplicationContextRunner()
                .withBean(AdminAccounts.class, () -> mock(AdminAccounts.class))
                .withUserConfiguration(AdminBootstrap.class)
                .withPropertyValues("POSTFLY_ADMIN_EMAIL=" + EMAIL)
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidAdminSettingException.class)
                                .hasMessage(
                                        "POSTFLY_ADMIN_EMAIL is set, but"
                                                + " POSTFLY_ADMIN_PASSWORD is not."));
    }

    @Test
    void resetOfAUserThatDoesNotExistStopsTheStart() {
        AdminAccounts noSuchUser = mock(AdminAccounts.class);
        when(noSuchUser.createFirst(any(), any())).thenReturn(Optional.empty());
        when(noSuchUser.resetPassword(any(), any())).thenReturn(PasswordReset.NO_SUCH_USER);

        new ApplicationContextRunner()
                .withBean(AdminAccounts.class, () -> noSuchUser)
                .withUserConfiguration(AdminBootstrap.class)
                .withPropertyValues(
                        "POSTFLY_ADMIN_EMAIL=" + EMAIL,
                        "POSTFLY_ADMIN_PASSWORD=correct horse battery staple",
                        "POSTFLY_ADMIN_PASSWORD_RESET=true")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .isInstanceOf(InvalidAdminSettingException.class)
                                .hasMessageStartingWith(
                                        "POSTFLY_ADMIN_PASSWORD_RESET is true, but no user"
                                                + " has the email address"));
    }

    @Test
    void startWithoutSettingsOnlyLooksWhetherThereIsAUser() {
        AdminAccounts onlyAsked = mock(AdminAccounts.class);

        new ApplicationContextRunner()
                .withBean(AdminAccounts.class, () -> onlyAsked)
                .withUserConfiguration(AdminBootstrap.class)
                .run(context -> assertThat(context).hasNotFailed());

        verify(onlyAsked).setupRequired();
        verifyNoMoreInteractions(onlyAsked);
    }
}
