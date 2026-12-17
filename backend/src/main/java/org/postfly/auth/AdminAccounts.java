package org.postfly.auth;

import java.util.Optional;
import java.util.UUID;
import org.postfly.common.InvalidInputException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates the admin account and changes its password. */
@Service
public class AdminAccounts {

    /** What {@link #resetPassword} did. */
    public enum PasswordReset {
        CHANGED,
        /** The user had this password already. */
        UNCHANGED,
        NO_SUCH_USER
    }

    private final UserRepository users;
    private final SessionRepository sessions;
    private final PasswordEncoder passwords;

    AdminAccounts(UserRepository users, SessionRepository sessions, PasswordEncoder passwords) {
        this.users = users;
        this.sessions = sessions;
        this.passwords = passwords;
    }

    /** Whether nobody can sign in yet, because there is no user. */
    @Transactional(readOnly = true)
    public boolean setupRequired() {
        return users.count() == 0;
    }

    /**
     * Creates the first admin, if there is no user yet. If two try this at the same moment, one of
     * them creates the admin and the other one gets nothing.
     *
     * @return the new admin, or nothing if a user exists already
     * @throws InvalidInputException if the email or the password cannot be used
     */
    @Transactional
    public Optional<User> createFirst(String email, String password) {
        String address = EmailAddress.normalize(email);
        PasswordRules.check(password);
        // Looked at before the hashing, which is the expensive part: once the admin exists, a
        // call costs one small query.
        if (users.count() > 0) {
            return Optional.empty();
        }
        String hash = passwords.encode(password);
        users.lockAgainstChanges();
        if (users.count() > 0) {
            return Optional.empty();
        }
        return Optional.of(users.saveAndFlush(new User(address, hash)));
    }

    /**
     * Gives the user with this email a new password, and signs the user out everywhere: whoever is
     * signed in with the old password may be the reason for the new one.
     *
     * @throws InvalidInputException if the email or the password cannot be used
     */
    @Transactional
    public PasswordReset resetPassword(String email, String password) {
        String address = EmailAddress.normalize(email);
        PasswordRules.check(password);
        User user = users.findByEmail(address).orElse(null);
        if (user == null) {
            return PasswordReset.NO_SUCH_USER;
        }
        if (passwords.matches(password, user.getPasswordHash())) {
            return PasswordReset.UNCHANGED;
        }
        user.changePassword(passwords.encode(password));
        sessions.deleteByUser(user);
        return PasswordReset.CHANGED;
    }

    /**
     * Hashes the password of a user again, the way passwords are hashed now. Called at a sign-in,
     * which is the only time that Postfly has the password.
     *
     * @param checkedHash the hash that the password was checked against. If the user has another
     *     one by now, the password was changed in the meantime, and nothing happens.
     */
    @Transactional
    public void renewHash(UUID userId, String checkedHash, String password) {
        users.findById(userId)
                .filter(user -> user.getPasswordHash().equals(checkedHash))
                .ifPresent(user -> user.changePassword(passwords.encode(password)));
    }
}
