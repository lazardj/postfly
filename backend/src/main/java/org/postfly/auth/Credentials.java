package org.postfly.auth;

import java.util.Optional;
import org.postfly.common.InvalidInputException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Checks an email address and a password at a sign-in.
 *
 * <p>The answer says the same and takes as long whether the address is unknown or the password is
 * wrong, so that nobody can find out by asking which addresses have an account.
 */
@Service
class Credentials {

    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final AdminAccounts accounts;

    /**
     * The hash of a password that nobody has. A password for an unknown address is checked against
     * it, which takes as long as checking the password of a user.
     */
    private final String hashOfNoPassword;

    Credentials(UserRepository users, PasswordEncoder passwords, AdminAccounts accounts) {
        this.users = users;
        this.passwords = passwords;
        this.accounts = accounts;
        this.hashOfNoPassword = passwords.encode(SessionToken.create());
    }

    /**
     * The user with this address and this password, if there is one.
     *
     * @throws InvalidInputException if the address or the password is missing, or if the address is
     *     none. That says nothing about who has an account.
     */
    Optional<User> check(String email, String password) {
        String address = EmailAddress.normalize(email);
        PasswordRules.checkThatThereIsOne(password);
        if (PasswordRules.isTooLong(password)) {
            return Optional.empty();
        }
        User user = users.findByEmail(address).orElse(null);
        String hash = user == null ? hashOfNoPassword : user.getPasswordHash();
        boolean matches = passwords.matches(password, hash);
        if (user == null || !matches) {
            return Optional.empty();
        }
        if (passwords.upgradeEncoding(hash)) {
            accounts.renewHash(user.getId(), hash, password);
        }
        return Optional.of(user);
    }
}
