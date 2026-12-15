package org.postfly.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.postfly.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Signing in and out, and the setup of a new instance. All of it is open to anyone. */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    /** The admin account exists already, so there is nothing left to set up. */
    static final String SETUP_DONE = "setup_done";

    static final String SETUP_DONE_MESSAGE = "The admin account exists already. Sign in instead.";

    /** No user has this email address and this password. Which of the two is wrong is not said. */
    static final String INVALID_CREDENTIALS = "invalid_credentials";

    static final String INVALID_CREDENTIALS_MESSAGE = "Email or password is incorrect.";

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AdminAccounts accounts;
    private final Credentials credentials;
    private final Sessions sessions;
    private final CsrfTokenRepository csrfTokens;

    AuthController(
            AdminAccounts accounts,
            Credentials credentials,
            Sessions sessions,
            CsrfTokenRepository csrfTokens) {
        this.accounts = accounts;
        this.credentials = credentials;
        this.sessions = sessions;
        this.csrfTokens = csrfTokens;
    }

    /**
     * @param setupRequired whether the admin account has yet to be created
     * @param user who is signed in, or {@code null}
     */
    record SessionView(boolean setupRequired, UserView user) {}

    record UserView(UUID id, String email) {}

    /** What the setup and a sign-in both take. */
    record EmailAndPassword(String email, String password) {

        /** Without the password, so that it cannot get into a log by accident. */
        @Override
        public String toString() {
            return "EmailAndPassword[email=%s, password=%s]"
                    .formatted(email, password == null ? null : "(not shown)");
        }
    }

    /** The web app asks this first, to know which page to show. */
    @GetMapping("/session")
    SessionView session(@AuthenticationPrincipal SignedIn signedIn) {
        if (signedIn != null) {
            return new SessionView(false, new UserView(signedIn.userId(), signedIn.email()));
        }
        return new SessionView(accounts.setupRequired(), null);
    }

    /**
     * Creates the admin account of an instance that has none, and signs the new admin in. Once the
     * account exists, the answer is {@code 409}, whatever the request holds.
     */
    @PostMapping("/setup")
    @ResponseStatus(HttpStatus.CREATED)
    SessionView setup(
            @RequestBody EmailAndPassword admin,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (!accounts.setupRequired()) {
            throw setupDone();
        }
        User created =
                accounts.createFirst(admin.email(), admin.password())
                        .orElseThrow(AuthController::setupDone);
        log.info("The admin account was created in the setup of the web UI.");
        return signIn(created, request, response);
    }

    /**
     * Signs a user in. A wrong password and an address that nobody has get the same answer, {@code
     * 401}.
     */
    @PostMapping("/login")
    SessionView login(
            @RequestBody EmailAndPassword login,
            HttpServletRequest request,
            HttpServletResponse response) {
        User user =
                credentials
                        .check(login.email(), login.password())
                        .orElseThrow(() ->
                                new ApiException(
                                        HttpStatus.UNAUTHORIZED,
                                        INVALID_CREDENTIALS,
                                        INVALID_CREDENTIALS_MESSAGE));
        return signIn(user, request, response);
    }

    /** Ends the session of the request. Signing out twice, or without a session, is fine. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        SessionCookie.read(request).ifPresent(sessions::end);
        SessionCookie.clear(request, response);
        renewCsrfToken(request, response);
    }

    private SessionView signIn(
            User user, HttpServletRequest request, HttpServletResponse response) {
        // A browser that signs in while it is signed in gets a new session in place of the old.
        SessionCookie.read(request).ifPresent(sessions::end);
        SessionCookie.set(request, response, sessions.start(user));
        renewCsrfToken(request, response);
        return new SessionView(false, new UserView(user.getId(), user.getEmail()));
    }

    /**
     * The CSRF token changes whenever the browser signs in or out, as Spring Security does it: a
     * token that someone got hold of before is worth nothing afterwards.
     */
    private void renewCsrfToken(HttpServletRequest request, HttpServletResponse response) {
        csrfTokens.saveToken(csrfTokens.generateToken(request), request, response);
    }

    private static ApiException setupDone() {
        return new ApiException(HttpStatus.CONFLICT, SETUP_DONE, SETUP_DONE_MESSAGE);
    }
}
