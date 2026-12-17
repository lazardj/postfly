package org.postfly.auth;

import org.postfly.auth.AdminAccounts.PasswordReset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.stereotype.Component;

/**
 * Creates the admin account from the environment when Postfly starts, and resets its password if
 * the environment says so.
 *
 * <p>This runs when every part of the application exists and before the web server takes its first
 * request. A new instance that is given its admin this way is therefore never open to whoever
 * reaches it first.
 */
@Component
class AdminBootstrap implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AdminAccounts accounts;
    private final AdminSettings settings;

    /**
     * @throws InvalidAdminSettingException if the settings cannot be used. Postfly does not start
     *     then.
     */
    @Autowired
    AdminBootstrap(AdminAccounts accounts, ConfigurableEnvironment environment) {
        this(accounts, AdminSettings.from(environment));
    }

    AdminBootstrap(AdminAccounts accounts, AdminSettings settings) {
        this.accounts = accounts;
        this.settings = settings;
    }

    /**
     * @throws InvalidAdminSettingException if the password of a user is to be reset who does not
     *     exist. Postfly does not start then.
     */
    @Override
    public void afterSingletonsInstantiated() {
        if (!settings.namesAnAccount()) {
            if (accounts.setupRequired()) {
                log.warn(
                        "Postfly has no admin account yet. Whoever reaches this instance first"
                                + " can create the account, and owns the instance from then on. If"
                                + " others can reach it, set {} and {} and start again: the account"
                                + " is then yours before anyone is answered.",
                        AdminSettings.EMAIL,
                        AdminSettings.PASSWORD);
            }
            return;
        }
        boolean created = accounts.createFirst(settings.email(), settings.password()).isPresent();
        if (created) {
            log.info(
                    "The admin account was created from {} and {}.",
                    AdminSettings.EMAIL,
                    AdminSettings.PASSWORD);
        }
        if (!settings.passwordReset()) {
            return;
        }
        String done = created ? "The account is new, so there was nothing to reset" : reset();
        log.warn(
                "{} is true. {}. Remove {} from the settings now: it is meant for one start, and"
                        + " while it stays, every start sets this password again.",
                AdminSettings.PASSWORD_RESET,
                done,
                AdminSettings.PASSWORD_RESET);
    }

    private String reset() {
        PasswordReset reset = accounts.resetPassword(settings.email(), settings.password());
        return switch (reset) {
            case CHANGED -> "The admin now has the password in " + AdminSettings.PASSWORD;
            case UNCHANGED ->
                    "The admin had the password in %s already, so nothing was changed"
                            .formatted(AdminSettings.PASSWORD);
            case NO_SUCH_USER -> throw InvalidAdminSettingException.resetOfAnUnknownUser();
        };
    }
}
