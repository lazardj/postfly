package org.postfly.auth;

import java.util.Locale;
import org.postfly.common.InvalidInputException;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * What the environment says about the admin account.
 *
 * @param email the address of the account in the form that {@link EmailAddress#normalize} returns,
 *     or {@code null} if the environment names no account
 * @param password the password of the account, or {@code null} if the environment names no account
 * @param passwordReset whether the account gets this password even if it exists already
 */
record AdminSettings(String email, String password, boolean passwordReset) {

    static final String EMAIL = "POSTFLY_ADMIN_EMAIL";
    static final String PASSWORD = "POSTFLY_ADMIN_PASSWORD";
    static final String PASSWORD_RESET = "POSTFLY_ADMIN_PASSWORD_RESET";

    /**
     * @throws InvalidAdminSettingException if the values cannot be used, or do not fit together
     */
    AdminSettings {
        email = email == null || email.isBlank() ? null : email;
        password = password == null || password.isEmpty() ? null : password;
        if (email != null && password == null) {
            throw InvalidAdminSettingException.oneWithoutTheOther(EMAIL, PASSWORD);
        }
        if (password != null && email == null) {
            throw InvalidAdminSettingException.oneWithoutTheOther(PASSWORD, EMAIL);
        }
        if (passwordReset && email == null) {
            throw InvalidAdminSettingException.resetWithoutAnAccount();
        }
        if (email != null) {
            try {
                email = EmailAddress.normalize(email);
            } catch (InvalidInputException e) {
                throw InvalidAdminSettingException.unusable(EMAIL, e);
            }
            try {
                PasswordRules.check(password);
            } catch (InvalidInputException e) {
                throw InvalidAdminSettingException.unusable(PASSWORD, e);
            }
        }
    }

    /**
     * Reads the three variables.
     *
     * <p>They are read as they are, and not through {@code application.yml} like the other
     * settings. Spring would look for placeholders in a value that takes that way. A password with
     * <code>${...}</code> or <code>#{...}</code> in it would then become another password without a
     * word, or stop the start with an error message that shows it.
     *
     * @throws InvalidAdminSettingException if the values cannot be used, or do not fit together
     */
    static AdminSettings from(ConfigurableEnvironment environment) {
        return new AdminSettings(
                read(environment, EMAIL),
                read(environment, PASSWORD),
                trueOrFalse(read(environment, PASSWORD_RESET)));
    }

    /** Whether the environment names an admin account. */
    boolean namesAnAccount() {
        return email != null;
    }

    /** Without the password, so that it cannot get into a log by accident. */
    @Override
    public String toString() {
        return "AdminSettings[email=%s, password=%s, passwordReset=%s]"
                .formatted(email, password == null ? null : "(not shown)", passwordReset);
    }

    private static String read(ConfigurableEnvironment environment, String name) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            Object value = source.getProperty(name);
            if (value != null) {
                return value.toString();
            }
        }
        return null;
    }

    private static boolean trueOrFalse(String value) {
        String word = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        return switch (word) {
            case "", "false" -> false;
            case "true" -> true;
            default -> throw InvalidAdminSettingException.notTrueOrFalse(PASSWORD_RESET);
        };
    }
}
