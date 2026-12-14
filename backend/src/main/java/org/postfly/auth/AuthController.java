package org.postfly.auth;

import java.util.UUID;
import org.postfly.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Who is signed in, and the setup of a new instance. */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    /** The admin account exists already, so there is nothing left to set up. */
    static final String SETUP_DONE = "setup_done";

    static final String SETUP_DONE_MESSAGE = "The admin account exists already. Sign in instead.";

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AdminAccounts accounts;

    AuthController(AdminAccounts accounts) {
        this.accounts = accounts;
    }

    /**
     * @param setupRequired whether the admin account has yet to be created
     * @param user who is signed in, or {@code null}
     */
    record SessionView(boolean setupRequired, UserView user) {}

    record UserView(UUID id, String email) {

        static UserView of(User user) {
            return new UserView(user.getId(), user.getEmail());
        }
    }

    record SetupRequest(String email, String password) {

        /** Without the password, so that it cannot get into a log by accident. */
        @Override
        public String toString() {
            return "SetupRequest[email=%s, password=%s]"
                    .formatted(email, password == null ? null : "(not shown)");
        }
    }

    /** Public: the web app asks this first, to know which page to show. */
    @GetMapping("/session")
    SessionView session() {
        return new SessionView(accounts.setupRequired(), null);
    }

    /**
     * Creates the admin account of an instance that has none. Public, because nobody can be signed
     * in yet. Once the account exists, the answer is {@code 409}, whatever the request holds.
     */
    @PostMapping("/setup")
    @ResponseStatus(HttpStatus.CREATED)
    UserView setup(@RequestBody SetupRequest request) {
        if (!accounts.setupRequired()) {
            throw setupDone();
        }
        User admin =
                accounts.createFirst(request.email(), request.password())
                        .orElseThrow(AuthController::setupDone);
        log.info("The admin account was created in the setup of the web UI.");
        return UserView.of(admin);
    }

    private static ApiException setupDone() {
        return new ApiException(HttpStatus.CONFLICT, SETUP_DONE, SETUP_DONE_MESSAGE);
    }
}
