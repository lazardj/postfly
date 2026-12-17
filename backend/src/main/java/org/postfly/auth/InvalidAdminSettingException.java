package org.postfly.auth;

import org.postfly.common.InvalidInputException;

/**
 * The settings for the admin account cannot be used as they are. Neither the message nor the advice
 * ever repeats the password.
 */
public class InvalidAdminSettingException extends RuntimeException {

    private final String action;

    private InvalidAdminSettingException(String message, String action) {
        super(message);
        this.action = action;
    }

    static InvalidAdminSettingException oneWithoutTheOther(String set, String missing) {
        return new InvalidAdminSettingException(
                "%s is set, but %s is not.".formatted(set, missing),
                ("Set both to have the admin account created when Postfly starts. Set neither to"
                                + " create it in the web UI. %s is the email address that the admin"
                                + " signs in with.")
                        .formatted(AdminSettings.EMAIL));
    }

    static InvalidAdminSettingException resetWithoutAnAccount() {
        return new InvalidAdminSettingException(
                "%s is true, but %s and %s are not set."
                        .formatted(
                                AdminSettings.PASSWORD_RESET,
                                AdminSettings.EMAIL,
                                AdminSettings.PASSWORD),
                ("Set %s to the email address that the admin signs in with and %s to the new"
                                + " password. Or remove %s.")
                        .formatted(
                                AdminSettings.EMAIL,
                                AdminSettings.PASSWORD,
                                AdminSettings.PASSWORD_RESET));
    }

    static InvalidAdminSettingException notTrueOrFalse(String variable) {
        return new InvalidAdminSettingException(
                "%s must be true or false.".formatted(variable),
                ("Set %s to true to give the admin account the password in %s once, and remove it"
                                + " after that start.")
                        .formatted(variable, AdminSettings.PASSWORD));
    }

    /**
     * @param problem what is wrong with the value, in words that are safe to show
     */
    static InvalidAdminSettingException unusable(String variable, InvalidInputException problem) {
        String rules =
                variable.equals(AdminSettings.PASSWORD)
                        ? "A password has %d to %d characters."
                                .formatted(PasswordRules.MIN_LENGTH, PasswordRules.MAX_LENGTH)
                        : "For example: admin@example.com";
        return new InvalidAdminSettingException(
                "%s cannot be used. %s".formatted(variable, problem.getMessage()),
                "Change %s. %s".formatted(variable, rules));
    }

    static InvalidAdminSettingException resetOfAnUnknownUser() {
        return new InvalidAdminSettingException(
                "%s is true, but no user has the email address in %s."
                        .formatted(AdminSettings.PASSWORD_RESET, AdminSettings.EMAIL),
                ("Set %s to the email address that the admin signs in with. This statement shows"
                                + " it, run in Postfly's database: SELECT email FROM users. Or"
                                + " remove %s.")
                        .formatted(AdminSettings.EMAIL, AdminSettings.PASSWORD_RESET));
    }

    /** What to do about it. */
    String action() {
        return action;
    }
}
