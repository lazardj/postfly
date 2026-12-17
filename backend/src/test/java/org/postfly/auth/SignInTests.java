package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.ApiAnswers;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestData;
import org.postfly.auth.AdminAccounts.PasswordReset;
import org.postfly.auth.AuthController.EmailAndPassword;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signing in and out over HTTP, and what the cookie of a session does afterwards. These tests
 * commit their rows and clean up afterwards.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class SignInTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String WRONG_PASSWORD = "not the password of ana";
    private static final String CSRF_TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e";

    /** A token of the right form that belongs to no session. */
    private static final String NO_SESSION = "kQ3uX0yJ8mVbT1cZr5nLw9dHs2fGa7pEoIiUuYyTtRr";

    /** Nothing answers here, so a request that is signed in gets 404 and any other gets 401. */
    private static final String NEEDS_A_SIGN_IN = "/api/nothing-here";

    private static final String SIGNED_OUT = "{\"setupRequired\": false, \"user\": null}";

    /** As the response of MockMvc repeats it. The real server writes the day as {@code 01}. */
    private static final String CLEARED =
            "postfly_session=; Path=/; Max-Age=0; Expires=Thu, 1 Jan 1970 00:00:00 GMT; HttpOnly;"
                    + " SameSite=Lax";

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @Autowired private AdminAccounts accounts;

    @Autowired private UserRepository users;

    @Autowired private PasswordEncoder passwords;

    @Autowired private JdbcClient jdbc;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private User ana;

    @BeforeEach
    void createTheAdmin() {
        data.deleteEverything();
        ana = accounts.createFirst(EMAIL, PASSWORD).orElseThrow();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // Signing in

    @Test
    void signInAnswersWhoIsSignedInAndSetsTheCookieOfTheSession() {
        MvcTestResult result = login(EMAIL, PASSWORD);

        assertThat(result)
                .hasStatusOk()
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
        Cookie cookie = result.getResponse().getCookie("postfly_session");
        assertThat(cookie).isNotNull();
        assertThat(SessionToken.hasTheForm(cookie.getValue())).isTrue();
        assertThat(cookie.isHttpOnly()).as("no script can read it").isTrue();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getMaxAge()).as("30 days").isEqualTo(30 * 24 * 60 * 60);
        assertThat(cookie.getSecure()).as("the request came over plain HTTP").isFalse();
        assertThat(cookie.getDomain()).isNull();
    }

    @Test
    void cookieOfTheSessionIsForHttpsOnlyWhenTheSignInCameOverHttps() {
        MvcTestResult result =
                withToken(mvc.post())
                        .uri("/api/auth/login")
                        .secure(true)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(EMAIL, PASSWORD))
                        .exchange();

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getCookie("postfly_session").getSecure()).isTrue();
    }

    @Test
    void signInStartsASessionInTheDatabaseThatHoldsTheHashOfTheToken() {
        Instant before = Instant.now().minusSeconds(5);

        Cookie session = signIn();

        Map<String, Object> row = onlySession();
        Instant createdAt = ((Timestamp) row.get("created_at")).toInstant();
        assertThat(row)
                .containsEntry("user_id", ana.getId())
                .containsEntry("token_hash", SessionToken.hash(session.getValue()))
                .containsEntry("last_seen_at", row.get("created_at"))
                .containsEntry("expires_at", Timestamp.from(createdAt.plus(Duration.ofDays(30))))
                .doesNotContainValue(session.getValue());
        assertThat(createdAt).isBetween(before, Instant.now().plusSeconds(5));
    }

    @Test
    void signInTakesTheAddressInAnySpelling() {
        assertThat(login(" Ana@Example.TEST ", PASSWORD))
                .hasStatusOk()
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
    }

    @Test
    void cookieOfASignInSignsTheRequestsAfterItIn() {
        Cookie session = signIn();

        MvcTestResult view = mvc.get().uri("/api/auth/session").cookie(session).exchange();
        assertThat(view).hasStatusOk().bodyJson().isStrictlyEqualTo(signedIn(ana));
        assertThat(setCookies(view, "postfly_session")).as("the cookie stays as it is").isEmpty();
        assertThat(mvc.get().uri(NEEDS_A_SIGN_IN).cookie(session))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("not_found");

        assertThat(mvc.get().uri("/api/auth/session"))
                .as("without the cookie")
                .bodyJson()
                .isStrictlyEqualTo(SIGNED_OUT);
        assertThat(mvc.get().uri(NEEDS_A_SIGN_IN))
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
    }

    /**
     * Spring Security takes a signed-in request for a new sign-in, unless it finds the user where
     * it looks, and gives the browser a new CSRF token then. That must not happen with every
     * request: the web app would send a token that is no longer the one of the browser.
     */
    @Test
    void requestThatIsSignedInLeavesTheCsrfTokenOfTheBrowserAsItIs() {
        Cookie session = signIn();

        MvcTestResult read =
                withToken(mvc.get()).uri("/api/auth/session").cookie(session).exchange();
        MvcTestResult write = withToken(mvc.post()).uri(NEEDS_A_SIGN_IN).cookie(session).exchange();

        assertThat(read).hasStatusOk().bodyJson().isStrictlyEqualTo(signedIn(ana));
        assertThat(read.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(write).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(write.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    /** The cookie says who asks. That the web app asks, and not another site, says the token. */
    @Test
    void requestThatIsSignedInStillNeedsTheCsrfTokenToChangeSomething() {
        Cookie session = signIn();

        assertThat(mvc.post().uri(NEEDS_A_SIGN_IN).cookie(session))
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(withToken(mvc.post()).uri(NEEDS_A_SIGN_IN).cookie(session))
                .hasStatus(HttpStatus.NOT_FOUND);
    }

    /**
     * The CSRF token is checked first. A request that another site made the browser send is refused
     * before Postfly looks at its session: it costs no look at the database, and it cannot make the
     * browser lose its cookie.
     */
    @Test
    void requestWithoutACsrfTokenIsRefusedBeforeItsSessionIsLookedAt() {
        Cookie ofNoSession = new Cookie("postfly_session", NO_SESSION);

        MvcTestResult result = mvc.post().uri(NEEDS_A_SIGN_IN).cookie(ofNoSession).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(setCookies(result, "postfly_session"))
                .as("the cookie is cleared only when the session was looked up")
                .isEmpty();
    }

    // What signs nobody in

    static Stream<Arguments> credentialsOfNobody() {
        return Stream.of(
                arguments(EMAIL, WRONG_PASSWORD),
                arguments(EMAIL, PASSWORD + " "),
                arguments(EMAIL, "CORRECT HORSE BATTERY STAPLE"),
                arguments(EMAIL, "pw-short"),
                arguments(EMAIL, "long-pass-" + "x".repeat(119)),
                arguments("eve@example.test", PASSWORD),
                arguments("eve@example.test", WRONG_PASSWORD),
                arguments("ana@example.test.invalid", PASSWORD));
    }

    @ParameterizedTest
    @MethodSource("credentialsOfNobody")
    void signInWithWrongCredentialsIsRefusedWithoutSayingWhatIsWrong(
            String email, String password, CapturedOutput output) {
        MvcTestResult result = login(email, password);

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .bodyJson()
                .isStrictlyEqualTo(error("invalid_credentials", "Email or password is incorrect."));
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .as("a browser would ask for a password in a dialog of its own")
                .isNull();
        assertThat(sessionCount()).isZero();
        assertThat(output.getAll()).doesNotContain(password, "pw-short", "long-pass-");
    }

    /** Otherwise the answer would tell which addresses have an account. */
    @Test
    void addressThatNobodyHasGetsTheAnswerOfAWrongPassword() throws Exception {
        MvcTestResult wrongPassword = login(EMAIL, WRONG_PASSWORD);
        MvcTestResult unknownAddress = login("eve@example.test", WRONG_PASSWORD);

        assertThat(unknownAddress.getResponse().getStatus())
                .isEqualTo(wrongPassword.getResponse().getStatus())
                .isEqualTo(401);
        assertThat(unknownAddress.getResponse().getContentAsString())
                .isEqualTo(wrongPassword.getResponse().getContentAsString());
        assertThat(headersOf(unknownAddress)).isEqualTo(headersOf(wrongPassword));
    }

    static Stream<Arguments> inputThatCannotBeUsed() {
        String password = "\"password\": \"correct horse battery staple\"";
        String email = "\"email\": \"ana@example.test\"";
        String noAddress = "Enter an email address.";
        String noPassword = "Enter a password.";
        return Stream.of(
                arguments("{" + password + "}", "email", noAddress),
                arguments("{\"email\": null, " + password + "}", "email", noAddress),
                arguments("{\"email\": \"\", " + password + "}", "email", noAddress),
                arguments(
                        "{\"email\": \"ana\", " + password + "}",
                        "email",
                        "This is not an email address."),
                arguments("{" + email + "}", "password", noPassword),
                arguments("{" + email + ", \"password\": null}", "password", noPassword),
                arguments("{" + email + ", \"password\": \"\"}", "password", noPassword),
                arguments("{}", "email", noAddress));
    }

    @ParameterizedTest
    @MethodSource("inputThatCannotBeUsed")
    void signInNamesTheFieldThatCannotBeUsed(String body, String field, String message) {
        MvcTestResult result = loginWith(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .isStrictlyEqualTo(
                        """
                        {"error": {
                          "code": "invalid_input",
                          "message": "%s",
                          "details": {"field": "%s"}
                        }}
                        """
                                .formatted(message, field));
        assertThat(setCookies(result, "postfly_session")).isEmpty();
        assertThat(sessionCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "null",
                "[]",
                "{\"email\": \"ana@example.test\", \"password\": \"pass-that-is-cut-off",
                "{\"email\": \"ana@example.test\", \"password\": pass-without-quotes}",
                "email=ana@example.test&password=pass-in-a-form"
            })
    void signInRefusesABodyThatIsNotAJsonObjectWithoutRepeatingIt(
            String body, CapturedOutput output) throws Exception {
        MvcTestResult result = loginWith(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("pass-");
        assertThat(output.getAll()).doesNotContain("pass-");
        assertThat(sessionCount()).isZero();
    }

    /**
     * A number is no password, not even where the password is the digits of the number. Jackson
     * alone would read the number as that text and sign the request in.
     */
    @Test
    void numberDoesNotSignInWhereThePasswordIsItsDigits() {
        String digits = "314159265358979";
        accounts.resetPassword(EMAIL, digits);

        MvcTestResult result =
                loginWith("{\"email\": \"%s\", \"password\": %s}".formatted(EMAIL, digits));

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(setCookies(result, "postfly_session")).isEmpty();
        assertThat(sessionCount()).isZero();
        assertThat(login(EMAIL, digits)).as("the text is the password").hasStatus(HttpStatus.OK);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"email\": 5, \"password\": \"correct horse battery staple\"}",
                "{\"email\": true, \"password\": \"correct horse battery staple\"}",
                "{\"email\": [\"ana@example.test\"], \"password\": \"correct horse battery"
                        + " staple\"}",
                "{\"email\": \"ana@example.test\", \"password\": 1.5}",
                "{\"email\": \"ana@example.test\", \"password\": false}",
                "{\"email\": \"ana@example.test\", \"password\": {\"is\": \"a\"}}"
            })
    void signInTakesNoValueOfAnotherKindForATextAndCountsNoAttempt(String body) {
        MvcTestResult result = loginWith(body);

        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_body");
        assertThat(sessionCount()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM sign_in_attempts").query(Long.class).single())
                .as("a body that cannot be read is no guess at a password")
                .isZero();
    }

    /** With the right password too: what the field asked for would not have happened. */
    @ParameterizedTest
    @ValueSource(strings = {"remember", "rememberMe", "Password", "totp"})
    void signInRefusesAFieldThatItDoesNotTakeAndCountsNoAttempt(String field) {
        MvcTestResult result =
                loginWith(
                        "{\"email\": \"%s\", \"password\": \"%s\", \"%s\": true}"
                                .formatted(EMAIL, PASSWORD, field));

        ApiAnswers.assertRefused(
                result,
                field,
                "The request has a field that this URL does not take. It takes: email, password.");
        assertThat(setCookies(result, "postfly_session")).isEmpty();
        assertThat(sessionCount()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM sign_in_attempts").query(Long.class).single())
                .as("a body that the URL does not take is no guess at a password")
                .isZero();
        assertThat(login(EMAIL, PASSWORD)).as("without the field").hasStatus(HttpStatus.OK);
    }

    @Test
    void signInTakesJsonOnly() {
        MvcTestResult result =
                withToken(mvc.post())
                        .uri("/api/auth/login")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content("email=ana@example.test&password=correct horse battery staple")
                        .exchange();

        assertThat(result).hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(sessionCount()).isZero();
    }

    /** Otherwise a page of another site could sign the visitor in to an account of its choosing. */
    @Test
    void signInWithoutACsrfTokenIsRefused() {
        MvcTestResult result =
                mvc.post()
                        .uri("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(EMAIL, PASSWORD))
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(setCookies(result, "postfly_session")).isEmpty();
        assertThat(sessionCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/login", "/api/auth/logout"})
    void signInAndSignOutTakePostOnly(String uri) {
        Cookie session = signIn();

        assertThat(mvc.get().uri(uri).cookie(session))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .hasHeader(HttpHeaders.ALLOW, "POST")
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
        assertThat(withToken(mvc.delete()).uri(uri).cookie(session))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(sessionCount()).as("the session is still there").isEqualTo(1);
    }

    // The CSRF token

    /** As Spring Security does it: what someone knew of the browser before is worth nothing now. */
    @Test
    void signInGivesTheBrowserANewCsrfToken() {
        MvcTestResult result = login(EMAIL, PASSWORD);

        Cookie token = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(token).isNotNull();
        assertThat(UUID.fromString(token.getValue())).isNotNull();
        assertThat(token.getValue()).isNotEqualTo(CSRF_TOKEN);
        assertThat(token.isHttpOnly()).as("the web app has to read it").isFalse();
        assertThat(token.getPath()).isEqualTo("/");
        assertThat(token.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(setCookies(result, "XSRF-TOKEN")).hasSize(1);

        Cookie session = new Cookie("postfly_session", sessionTokenOf(result));
        assertThat(
                        mvc.post()
                                .uri("/api/auth/logout")
                                .cookie(session, new Cookie("XSRF-TOKEN", token.getValue()))
                                .header("X-XSRF-TOKEN", token.getValue()))
                .as("the new token is the one to send from now on")
                .hasStatus(HttpStatus.NO_CONTENT);
    }

    @Test
    void signInThatIsRefusedLeavesTheCsrfTokenOfTheBrowserAsItIs() {
        MvcTestResult result = login(EMAIL, WRONG_PASSWORD);

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(setCookies(result, "XSRF-TOKEN")).isEmpty();
    }

    // More than one sign-in

    @Test
    void signInOfABrowserThatIsSignedInStartsANewSessionInPlaceOfTheOld() {
        Cookie first = signIn();

        MvcTestResult again =
                withToken(mvc.post())
                        .uri("/api/auth/login")
                        .cookie(first)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(EMAIL, PASSWORD))
                        .exchange();

        assertThat(again).hasStatusOk();
        assertThat(setCookies(again, "postfly_session")).hasSize(1);
        Cookie second = new Cookie("postfly_session", sessionTokenOf(again));
        assertThat(second.getValue()).isNotEqualTo(first.getValue());
        assertThat(onlySession()).containsEntry("token_hash", SessionToken.hash(second.getValue()));
        assertThat(mvc.get().uri("/api/auth/session").cookie(second))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
        assertThat(mvc.get().uri("/api/auth/session").cookie(first))
                .bodyJson()
                .isStrictlyEqualTo(SIGNED_OUT);
    }

    @Test
    void signInThatIsRefusedLeavesTheSessionOfTheBrowserAlone() {
        Cookie session = signIn();

        MvcTestResult refused =
                withToken(mvc.post())
                        .uri("/api/auth/login")
                        .cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(EMAIL, WRONG_PASSWORD))
                        .exchange();

        assertThat(refused).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(refused.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
    }

    /** The cookie of no session is cleared on the way in. The answer must not also set it. */
    @Test
    void signInWithTheCookieOfASessionThatIsGoneSetsTheCookieOnce() {
        MvcTestResult result =
                withToken(mvc.post())
                        .uri("/api/auth/login")
                        .cookie(new Cookie("postfly_session", NO_SESSION))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(EMAIL, PASSWORD))
                        .exchange();

        assertThat(result).hasStatusOk();
        assertThat(setCookies(result, "postfly_session"))
                .singleElement()
                .asString()
                .startsWith("postfly_session=" + sessionTokenOf(result) + "; ")
                .contains("Max-Age=2592000");
        assertThat(mvc.get().uri("/api/auth/session").cookie(sessionCookieOf(result)))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
    }

    @Test
    void everySignInHasASessionOfItsOwnAndASignOutEndsOnlyItsOwn() {
        Cookie laptop = signIn();
        Cookie phone = signIn();
        assertThat(laptop.getValue()).isNotEqualTo(phone.getValue());
        assertThat(sessionCount()).isEqualTo(2);

        assertThat(logout(laptop)).hasStatus(HttpStatus.NO_CONTENT);

        assertThat(mvc.get().uri("/api/auth/session").cookie(laptop))
                .bodyJson()
                .isStrictlyEqualTo(SIGNED_OUT);
        assertThat(mvc.get().uri("/api/auth/session").cookie(phone))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
        assertThat(onlySession()).containsEntry("token_hash", SessionToken.hash(phone.getValue()));
    }

    // Signing out

    @Test
    void signOutEndsTheSessionAndClearsItsCookie() throws Exception {
        Cookie session = signIn();

        MvcTestResult result = logout(session);

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(result.getResponse().getContentAsString()).isEmpty();
        assertThat(setCookies(result, "postfly_session")).containsExactly(CLEARED);
        assertThat(sessionCount()).isZero();
        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .bodyJson()
                .isStrictlyEqualTo(SIGNED_OUT);
        assertThat(mvc.get().uri(NEEDS_A_SIGN_IN).cookie(session))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void signOutGivesTheBrowserANewCsrfToken() {
        MvcTestResult result = logout(signIn());

        assertThat(setCookies(result, "XSRF-TOKEN")).hasSize(1);
        assertThat(result.getResponse().getCookie("XSRF-TOKEN").getValue())
                .isNotEqualTo(CSRF_TOKEN)
                .hasSize(36);
    }

    @ParameterizedTest
    @ValueSource(strings = {NO_SESSION, "not-a-token", ""})
    void signOutWithTheCookieOfNoSessionIsFine(String value) {
        signIn();

        MvcTestResult result = logout(new Cookie("postfly_session", value));

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(setCookies(result, "postfly_session")).containsExactly(CLEARED);
        assertThat(sessionCount()).as("the session of someone else is still there").isEqualTo(1);
    }

    @Test
    void signOutWithoutACookieIsFine() {
        signIn();

        MvcTestResult result = withToken(mvc.post()).uri("/api/auth/logout").exchange();

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(setCookies(result, "postfly_session")).containsExactly(CLEARED);
        assertThat(sessionCount()).isEqualTo(1);
    }

    @Test
    void signOutTwiceIsFine() {
        Cookie session = signIn();

        assertThat(logout(session)).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(logout(session)).hasStatus(HttpStatus.NO_CONTENT);
    }

    /** Otherwise a page of another site could sign the visitor out. */
    @Test
    void signOutWithoutACsrfTokenIsRefusedAndLeavesTheSession() {
        Cookie session = signIn();

        MvcTestResult result = mvc.post().uri("/api/auth/logout").cookie(session).exchange();

        assertThat(result)
                .hasStatus(HttpStatus.FORBIDDEN)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("csrf_token_invalid");
        assertThat(setCookies(result, "postfly_session")).isEmpty();
        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
    }

    // Sessions that are over

    @ParameterizedTest
    @ValueSource(strings = {NO_SESSION, "not-a-token", "", "' OR 1=1 --"})
    void cookieOfNoSessionSignsNobodyInAndIsCleared(String value) {
        signIn();
        Cookie cookie = new Cookie("postfly_session", value);

        MvcTestResult view = mvc.get().uri("/api/auth/session").cookie(cookie).exchange();
        MvcTestResult other = mvc.get().uri(NEEDS_A_SIGN_IN).cookie(cookie).exchange();

        assertThat(view).hasStatusOk().bodyJson().isStrictlyEqualTo(SIGNED_OUT);
        assertThat(setCookies(view, "postfly_session")).containsExactly(CLEARED);
        assertThat(other).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(setCookies(other, "postfly_session")).containsExactly(CLEARED);
        assertThat(sessionCount()).as("the session of someone else is still there").isEqualTo(1);
    }

    /** The hash is what the database holds. Whoever reads it there must not get in with it. */
    @Test
    void hashOfATokenSignsNobodyIn() {
        Cookie session = signIn();
        Cookie hash = new Cookie("postfly_session", SessionToken.hash(session.getValue()));

        assertThat(mvc.get().uri("/api/auth/session").cookie(hash))
                .bodyJson()
                .isStrictlyEqualTo(SIGNED_OUT);
        assertThat(mvc.get().uri(NEEDS_A_SIGN_IN).cookie(hash)).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void sessionEndsThirtyDaysAfterTheSignIn() {
        Cookie session = signIn();
        jdbc.sql("UPDATE sessions SET created_at = ?, expires_at = ?")
                .param(ago(Duration.ofDays(30).plusMinutes(1)))
                .param(ago(Duration.ofMinutes(1)))
                .update();

        MvcTestResult view = mvc.get().uri("/api/auth/session").cookie(session).exchange();

        assertThat(view).hasStatusOk().bodyJson().isStrictlyEqualTo(SIGNED_OUT);
        assertThat(setCookies(view, "postfly_session")).containsExactly(CLEARED);
        assertThat(sessionCount()).as("a session that is over is deleted").isZero();
        assertThat(mvc.get().uri(NEEDS_A_SIGN_IN).cookie(session))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void sessionEndsWhenNobodyUsedItForSevenDays() {
        Cookie session = signIn();
        lastSeen(Duration.ofDays(7).plusMinutes(1));

        MvcTestResult other = mvc.get().uri(NEEDS_A_SIGN_IN).cookie(session).exchange();

        assertThat(other).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(setCookies(other, "postfly_session")).containsExactly(CLEARED);
        assertThat(sessionCount()).isZero();
    }

    @Test
    void sessionThatWasUsedWithinSevenDaysGoesOn() {
        Cookie session = signIn();
        lastSeen(Duration.ofDays(7).minusHours(1));

        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));

        assertThat(lastSeenAt())
                .as("the use is noted, so the seven days start again")
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    /** Noting every use would write to the database for every request of the web app. */
    @Test
    void useOfASessionIsNotedAboutOnceAMinute() {
        Cookie session = signIn();

        lastSeen(Duration.ofSeconds(30));
        Instant halfAMinuteAgo = lastSeenAt();
        assertThat(mvc.get().uri("/api/auth/session").cookie(session)).hasStatusOk();
        assertThat(lastSeenAt()).as("used half a minute ago").isEqualTo(halfAMinuteAgo);

        lastSeen(Duration.ofMinutes(2));
        assertThat(mvc.get().uri("/api/auth/session").cookie(session)).hasStatusOk();
        Instant noted = lastSeenAt();
        assertThat(noted).isCloseTo(Instant.now(), within(30, ChronoUnit.SECONDS));

        assertThat(mvc.get().uri("/api/auth/session").cookie(session)).hasStatusOk();
        assertThat(lastSeenAt()).as("used a moment ago").isEqualTo(noted);
    }

    @Test
    void sessionGoesWithItsUser() {
        Cookie session = signIn();

        jdbc.sql("DELETE FROM users").update();

        assertThat(sessionCount()).isZero();
        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .bodyJson()
                .isStrictlyEqualTo("{\"setupRequired\": true, \"user\": null}");
    }

    // A new password

    @Test
    void newPasswordSignsTheUserOutEverywhere() {
        Cookie laptop = signIn();
        Cookie phone = signIn();
        String newPassword = "a new password for ana";

        assertThat(accounts.resetPassword(EMAIL, newPassword)).isEqualTo(PasswordReset.CHANGED);

        assertThat(sessionCount()).isZero();
        assertThat(mvc.get().uri("/api/auth/session").cookie(laptop))
                .bodyJson()
                .isStrictlyEqualTo(SIGNED_OUT);
        assertThat(mvc.get().uri(NEEDS_A_SIGN_IN).cookie(phone)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(login(EMAIL, PASSWORD)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(login(EMAIL, newPassword)).hasStatusOk();
    }

    /** A start with the reset setting left on must not sign the admin out every time. */
    @Test
    void resetToThePasswordThatTheUserHasLeavesTheSessions() {
        Cookie session = signIn();

        assertThat(accounts.resetPassword(EMAIL, PASSWORD)).isEqualTo(PasswordReset.UNCHANGED);

        assertThat(mvc.get().uri("/api/auth/session").cookie(session))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ana));
    }

    @Test
    void newPasswordOfOneUserLeavesTheSessionsOfAnother() {
        String passwordOfBen = "the password of ben";
        User ben =
                users.saveAndFlush(new User("ben@example.test", passwords.encode(passwordOfBen)));
        signIn();
        MvcTestResult signInOfBen = login("ben@example.test", passwordOfBen);
        assertThat(signInOfBen).hasStatusOk().bodyJson().isStrictlyEqualTo(signedIn(ben));

        accounts.resetPassword(EMAIL, "a new password for ana");

        assertThat(onlySession()).containsEntry("user_id", ben.getId());
        assertThat(mvc.get().uri("/api/auth/session").cookie(sessionCookieOf(signInOfBen)))
                .bodyJson()
                .isStrictlyEqualTo(signedIn(ben));
    }

    // Outside the API

    @Test
    void sessionSignsInToTheApiAndToNothingElse() {
        Cookie session = signIn();

        assertThat(mvc.get().uri("/actuator/env").cookie(session))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/actuator/health", "/actuator/env", "/in/no-such-source"})
    void nothingOutsideTheApiLooksAtTheCookieOfASession(String uri) {
        Cookie cookie = new Cookie("postfly_session", NO_SESSION);

        MvcTestResult read = mvc.get().uri(uri).cookie(cookie).exchange();
        MvcTestResult write = withToken(mvc.post()).uri(uri).cookie(cookie).exchange();

        assertThat(read.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(write.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    // What a log could get hold of

    @Test
    void nothingOfASignInGetsIntoTheLog(CapturedOutput output) {
        Cookie session = signIn();
        login(EMAIL, WRONG_PASSWORD);
        mvc.get().uri("/api/auth/session").cookie(session).exchange();
        logout(session);

        assertThat(output.getAll())
                .doesNotContain(
                        PASSWORD,
                        WRONG_PASSWORD,
                        EMAIL,
                        session.getValue(),
                        SessionToken.hash(session.getValue()),
                        ana.getPasswordHash());
    }

    // Through the real server

    @Test
    void browserSignsInAndOutThroughTheRealServer() throws Exception {
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        URI base = URI.create("http://127.0.0.1:" + port);

        HttpResponse<String> start = http.send(get(base, "/api/auth/session", ""), asText());
        assertThat(start.statusCode()).isEqualTo(200);
        assertThat(json.readTree(start.body())).isEqualTo(json.readTree(SIGNED_OUT));
        String firstToken = valueOf(start, "XSRF-TOKEN");

        HttpResponse<String> login =
                http.send(
                        HttpRequest.newBuilder(base.resolve("/api/auth/login"))
                                .header("Content-Type", "application/json")
                                .header("Cookie", "XSRF-TOKEN=" + firstToken)
                                .header("X-XSRF-TOKEN", firstToken)
                                .POST(HttpRequest.BodyPublishers.ofString(body(EMAIL, PASSWORD)))
                                .build(),
                        asText());
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(json.readTree(login.body())).isEqualTo(json.readTree(signedIn(ana)));
        assertThat(login.headers().allValues("set-cookie"))
                .as("the session, a new CSRF token, and no session of the servlet container")
                .hasSize(2)
                .anySatisfy(cookie ->
                        assertThat(cookie)
                                .matches(
                                        "postfly_session=[A-Za-z0-9_-]{43}; Path=/;"
                                                + " Max-Age=2592000; Expires=[A-Za-z0-9,: ]+ GMT;"
                                                + " HttpOnly; SameSite=Lax"))
                .anySatisfy(cookie ->
                        assertThat(cookie)
                                .matches("XSRF-TOKEN=[0-9a-f-]{36}; Path=/; SameSite=Lax"));
        assertThat(login.headers().firstValue("cache-control").orElse("")).contains("no-store");
        String session = valueOf(login, "postfly_session");
        String token = valueOf(login, "XSRF-TOKEN");
        assertThat(token).isNotEqualTo(firstToken);
        String cookies = "postfly_session=" + session + "; XSRF-TOKEN=" + token;

        HttpResponse<String> view = http.send(get(base, "/api/auth/session", cookies), asText());
        assertThat(json.readTree(view.body())).isEqualTo(json.readTree(signedIn(ana)));
        assertThat(view.headers().allValues("set-cookie")).isEmpty();
        assertThat(http.send(get(base, NEEDS_A_SIGN_IN, cookies), asText()).statusCode())
                .isEqualTo(404);
        assertThat(http.send(get(base, NEEDS_A_SIGN_IN, ""), asText()).statusCode()).isEqualTo(401);

        HttpResponse<String> logout =
                http.send(
                        HttpRequest.newBuilder(base.resolve("/api/auth/logout"))
                                .header("Cookie", cookies)
                                .header("X-XSRF-TOKEN", token)
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        asText());
        assertThat(logout.statusCode()).isEqualTo(204);
        assertThat(logout.body()).isEmpty();
        assertThat(logout.headers().allValues("set-cookie"))
                .hasSize(2)
                .contains(
                        "postfly_session=; Path=/; Max-Age=0;"
                                + " Expires=Thu, 01 Jan 1970 00:00:00 GMT; HttpOnly; SameSite=Lax")
                .anySatisfy(cookie ->
                        assertThat(cookie)
                                .matches("XSRF-TOKEN=[0-9a-f-]{36}; Path=/; SameSite=Lax")
                                .doesNotContain(token));

        HttpResponse<String> after = http.send(get(base, "/api/auth/session", cookies), asText());
        assertThat(json.readTree(after.body())).isEqualTo(json.readTree(SIGNED_OUT));
        assertThat(http.send(get(base, NEEDS_A_SIGN_IN, cookies), asText()).statusCode())
                .isEqualTo(401);
    }

    /**
     * A session is a row in the database and nothing else. So it outlasts a restart, and it signs
     * in at every instance that shares the database: a second Postfly, which has never seen the
     * sign-in, takes the cookie.
     */
    @Test
    void sessionSignsInAtAnotherInstanceOnTheSameDatabase() throws Exception {
        Cookie session = signIn();
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        try (ConfigurableApplicationContext second =
                new SpringApplicationBuilder(PostflyApplication.class)
                        .properties(SecondPostfly.settings(database))
                        .run()) {
            String secondPort = second.getEnvironment().getRequiredProperty("local.server.port");
            assertThat(secondPort).isNotEqualTo(String.valueOf(port));
            URI base = URI.create("http://127.0.0.1:" + secondPort);
            String cookie = "postfly_session=" + session.getValue();

            HttpResponse<String> view = http.send(get(base, "/api/auth/session", cookie), asText());
            assertThat(json.readTree(view.body())).isEqualTo(json.readTree(signedIn(ana)));
            assertThat(http.send(get(base, NEEDS_A_SIGN_IN, cookie), asText()).statusCode())
                    .isEqualTo(404);
            assertThat(http.send(get(base, NEEDS_A_SIGN_IN, ""), asText()).statusCode())
                    .isEqualTo(401);
        }
    }

    // Helpers

    private MvcTestResult login(String email, String password) {
        return loginWith(body(email, password));
    }

    private MvcTestResult loginWith(String body) {
        return withToken(mvc.post())
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    /** Signs ana in. Returns the cookie of the new session, as a browser sends it back. */
    private Cookie signIn() {
        MvcTestResult result = login(EMAIL, PASSWORD);
        assertThat(result).hasStatusOk();
        return sessionCookieOf(result);
    }

    private MvcTestResult logout(Cookie session) {
        return withToken(mvc.post()).uri("/api/auth/logout").cookie(session).exchange();
    }

    private static Cookie sessionCookieOf(MvcTestResult result) {
        return new Cookie("postfly_session", sessionTokenOf(result));
    }

    private static String sessionTokenOf(MvcTestResult result) {
        Cookie cookie = result.getResponse().getCookie("postfly_session");
        assertThat(cookie).as("the cookie of the session").isNotNull();
        return cookie.getValue();
    }

    /** The {@code Set-Cookie} headers of the answer for the cookie with this name. */
    private static List<String> setCookies(MvcTestResult result, String name) {
        return result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> header.startsWith(name + "="))
                .toList();
    }

    private static Map<String, List<String>> headersOf(MvcTestResult result) {
        return result.getResponse().getHeaderNames().stream()
                .collect(
                        Collectors.toMap(
                                name -> name, name -> result.getResponse().getHeaders(name)));
    }

    private String body(String email, String password) {
        return json.writeValueAsString(new EmailAndPassword(email, password));
    }

    private static String signedIn(User user) {
        return "{\"setupRequired\": false, \"user\": {\"id\": \"%s\", \"email\": \"%s\"}}"
                .formatted(user.getId(), user.getEmail());
    }

    /** The body of an error that has nothing to add in its details. */
    private static String error(String code, String message) {
        return "{\"error\": {\"code\": \"%s\", \"message\": \"%s\", \"details\": {}}}"
                .formatted(code, message);
    }

    private Map<String, Object> onlySession() {
        List<Map<String, Object>> rows = jdbc.sql("SELECT * FROM sessions").query().listOfRows();
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private long sessionCount() {
        return jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single();
    }

    private Instant lastSeenAt() {
        return ((Timestamp) onlySession().get("last_seen_at")).toInstant();
    }

    /** Makes every session one that was last used this long ago. */
    private void lastSeen(Duration ago) {
        jdbc.sql("UPDATE sessions SET last_seen_at = ?").param(ago(ago)).update();
    }

    /**
     * A time in the past by the clock of this machine, which is the one that Postfly reads for its
     * sessions. The clock of the database is another one, and the two need not agree.
     */
    private static Timestamp ago(Duration ago) {
        return Timestamp.from(Instant.now().minus(ago));
    }

    /** The request of a browser that has its token and sends it back, as the web app does. */
    private static MockMvcTester.MockMvcRequestBuilder withToken(
            MockMvcTester.MockMvcRequestBuilder request) {
        return request.cookie(new Cookie("XSRF-TOKEN", CSRF_TOKEN))
                .header("X-XSRF-TOKEN", CSRF_TOKEN);
    }

    private static HttpRequest get(URI base, String path, String cookies) {
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path));
        if (!cookies.isEmpty()) {
            request.header("Cookie", cookies);
        }
        return request.build();
    }

    private static HttpResponse.BodyHandler<String> asText() {
        return HttpResponse.BodyHandlers.ofString();
    }

    /** The value that the answer sets for the cookie with this name. */
    private static String valueOf(HttpResponse<String> response, String name) {
        return response.headers().allValues("set-cookie").stream()
                .filter(header -> header.startsWith(name + "="))
                .map(header -> header.substring(name.length() + 1, header.indexOf(';')))
                .findFirst()
                .orElseThrow();
    }
}
