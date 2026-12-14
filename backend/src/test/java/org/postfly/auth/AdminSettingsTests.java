package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

class AdminSettingsTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";

    @Test
    void environmentThatNamesNoAccount() {
        AdminSettings settings = AdminSettings.from(new MockEnvironment());

        assertThat(settings).isEqualTo(new AdminSettings(null, null, false));
        assertThat(settings.namesAnAccount()).isFalse();
    }

    @Test
    void environmentThatNamesAnAccount() {
        AdminSettings settings =
                AdminSettings.from(
                        new MockEnvironment()
                                .withProperty("POSTFLY_ADMIN_EMAIL", " Ana@Example.test ")
                                .withProperty("POSTFLY_ADMIN_PASSWORD", PASSWORD));

        assertThat(settings.namesAnAccount()).isTrue();
        assertThat(settings.email()).as("as it is stored").isEqualTo(EMAIL);
        assertThat(settings.password()).isEqualTo(PASSWORD);
        assertThat(settings.passwordReset()).isFalse();
    }

    /**
     * Spring replaces these in a value that it reads the usual way: it would compute the first one
     * and look for a setting with the name in the second one.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "pa#{1+1}ss-with-an-expression",
                "pa${nope}ss-with-a-placeholder",
                "pa${nope:x}ss-with-a-default",
                "  spaces around it stay  "
            })
    void passwordIsReadAsItIs(String password) {
        AdminSettings settings =
                AdminSettings.from(
                        new MockEnvironment()
                                .withProperty("POSTFLY_ADMIN_EMAIL", EMAIL)
                                .withProperty("POSTFLY_ADMIN_PASSWORD", password));

        assertThat(settings.password()).isEqualTo(password);
    }

    /** As everywhere in Spring: a value given to this start wins over the environment. */
    @Test
    void firstPlaceThatHasAValueWins() {
        StandardEnvironment environment = new StandardEnvironment();
        environment
                .getPropertySources()
                .addLast(new MapPropertySource("last", Map.of("POSTFLY_ADMIN_EMAIL", "b@b.test")));
        environment
                .getPropertySources()
                .addFirst(
                        new MapPropertySource(
                                "first",
                                Map.of(
                                        "POSTFLY_ADMIN_EMAIL",
                                        EMAIL,
                                        "POSTFLY_ADMIN_PASSWORD",
                                        PASSWORD)));

        assertThat(AdminSettings.from(environment).email()).isEqualTo(EMAIL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", " True "})
    void resetIsAskedForWithTrue(String value) {
        assertThat(settings(EMAIL, PASSWORD, value).passwordReset()).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"false", "FALSE", " false ", "  "})
    void resetIsNotAskedForWithFalseOrNothing(String value) {
        assertThat(settings(EMAIL, PASSWORD, value).passwordReset()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "1", "on", "truee", "true false"})
    void resetMustBeTrueOrFalse(String value) {
        InvalidAdminSettingException failure = failure(EMAIL, PASSWORD, value);

        assertThat(failure).hasMessage("POSTFLY_ADMIN_PASSWORD_RESET must be true or false.");
        assertThat(failure.action())
                .isEqualTo(
                        "Set POSTFLY_ADMIN_PASSWORD_RESET to true to give the admin account the"
                                + " password in POSTFLY_ADMIN_PASSWORD once, and remove it after"
                                + " that start.");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void emailWithoutAPasswordIsAMistake(String password) {
        InvalidAdminSettingException failure = failure(EMAIL, password, null);

        assertThat(failure)
                .hasMessage("POSTFLY_ADMIN_EMAIL is set, but POSTFLY_ADMIN_PASSWORD is not.");
        assertThat(failure.action())
                .isEqualTo(
                        "Set both to have the admin account created when Postfly starts. Set"
                                + " neither to create it in the web UI. POSTFLY_ADMIN_EMAIL is the"
                                + " email address that the admin signs in with.");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void passwordWithoutAnEmailIsAMistake(String email) {
        InvalidAdminSettingException failure = failure(email, PASSWORD, null);

        assertThat(failure)
                .hasMessage("POSTFLY_ADMIN_PASSWORD is set, but POSTFLY_ADMIN_EMAIL is not.");
        assertThat(failure.action()).startsWith("Set both to have the admin account created");
    }

    @Test
    void resetWithoutAnAccountIsAMistake() {
        InvalidAdminSettingException failure = failure(null, null, "true");

        assertThat(failure)
                .hasMessage(
                        "POSTFLY_ADMIN_PASSWORD_RESET is true, but POSTFLY_ADMIN_EMAIL and"
                                + " POSTFLY_ADMIN_PASSWORD are not set.");
        assertThat(failure.action())
                .isEqualTo(
                        "Set POSTFLY_ADMIN_EMAIL to the email address that the admin signs in with"
                                + " and POSTFLY_ADMIN_PASSWORD to the new password. Or remove"
                                + " POSTFLY_ADMIN_PASSWORD_RESET.");
    }

    @Test
    void emailMustBeAnAddress() {
        InvalidAdminSettingException failure = failure("ana", PASSWORD, null);

        assertThat(failure)
                .hasMessage("POSTFLY_ADMIN_EMAIL cannot be used. This is not an email address.");
        assertThat(failure.action())
                .isEqualTo("Change POSTFLY_ADMIN_EMAIL. For example: admin@example.com");
    }

    @Test
    void passwordMustFollowTheRules() {
        InvalidAdminSettingException failure = failure(EMAIL, "short-S3cr", null);

        assertThat(failure)
                .hasMessage(
                        "POSTFLY_ADMIN_PASSWORD cannot be used. The password is too short. It"
                                + " needs at least 12 characters.");
        assertThat(failure.action())
                .isEqualTo("Change POSTFLY_ADMIN_PASSWORD. A password has 12 to 128 characters.");
    }

    /** What a secret gets when it is written into a file with a line break after it. */
    @Test
    void passwordWithALineBreakAtItsEndIsRejectedAndNotCutShort() {
        assertThat(failure(EMAIL, PASSWORD + "\n", null))
                .hasMessage(
                        "POSTFLY_ADMIN_PASSWORD cannot be used. The password has a line break or"
                                + " another character that cannot be typed.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"short-S3cr", "unTypable-S3cret\n"})
    void failureNeverShowsThePassword(String password) {
        String secret = password.strip();

        for (InvalidAdminSettingException failure :
                List.of(
                        failure(EMAIL, password, null),
                        failure(null, password, null),
                        failure("ana", password, "true"),
                        failure(EMAIL, password, "maybe"))) {
            assertThat(failure.getMessage()).doesNotContain(secret);
            assertThat(failure.action()).doesNotContain(secret);
            assertThat(failure.toString()).doesNotContain(secret);
        }
    }

    /** A record would print every value it holds. */
    @Test
    void settingsDoNotPrintThePassword() {
        assertThat(new AdminSettings(EMAIL, PASSWORD, true).toString())
                .isEqualTo(
                        "AdminSettings[email=ana@example.test, password=(not shown),"
                                + " passwordReset=true]")
                .doesNotContain(PASSWORD);
        assertThat(new AdminSettings(null, null, false).toString())
                .isEqualTo("AdminSettings[email=null, password=null, passwordReset=false]");
    }

    @Test
    void startupFailureSaysWhatIsWrongAndWhatToDo() {
        InvalidAdminSettingException failure = failure(EMAIL, null, null);

        FailureAnalysis analysis =
                new InvalidAdminSettingFailureAnalyzer()
                        .analyze(new IllegalStateException("The start failed", failure));

        assertThat(analysis.getDescription()).isEqualTo(failure.getMessage());
        assertThat(analysis.getAction()).isEqualTo(failure.action());
    }

    @Test
    void failureAnalyzerIsRegistered() {
        // Some of Spring Boot's own analyzers need constructor arguments; skip those.
        List<FailureAnalyzer> analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidAdminSettingFailureAnalyzer.class);
    }

    private static AdminSettings settings(String email, String password, String reset) {
        MockEnvironment environment = new MockEnvironment();
        if (email != null) {
            environment.setProperty("POSTFLY_ADMIN_EMAIL", email);
        }
        if (password != null) {
            environment.setProperty("POSTFLY_ADMIN_PASSWORD", password);
        }
        if (reset != null) {
            environment.setProperty("POSTFLY_ADMIN_PASSWORD_RESET", reset);
        }
        return AdminSettings.from(environment);
    }

    private static InvalidAdminSettingException failure(
            String email, String password, String reset) {
        InvalidAdminSettingException failure =
                catchThrowableOfType(
                        InvalidAdminSettingException.class, () -> settings(email, password, reset));
        assertThat(failure).as("the settings are refused").isNotNull();
        return failure;
    }
}
