package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SessionCookieTests {

    private static final String TOKEN = "kQ3uX0yJ8mVbT1cZr5nLw9dHs2fGa7pEoIiUuYyTtRr";

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Test
    void cookieIsHiddenFromScriptsAndNotSentForOtherSites() {
        SessionCookie.set(request, response, TOKEN);

        String cookie = response.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(cookie)
                .startsWith("postfly_session=" + TOKEN + "; Path=/; Max-Age=2592000; Expires=")
                .endsWith("; HttpOnly; SameSite=Lax")
                .doesNotContain("Secure", "Domain");
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).hasSize(1);
    }

    @Test
    void cookieLastsAsLongAsASessionCanLast() {
        SessionCookie.set(request, response, TOKEN);

        assertThat(response.getCookie("postfly_session").getMaxAge())
                .isEqualTo((int) Sessions.LIFETIME.toSeconds())
                .isEqualTo(30 * 24 * 60 * 60);
    }

    @Test
    void cookieIsForHttpsOnlyWhenTheRequestCameOverHttps() {
        request.setSecure(true);

        SessionCookie.set(request, response, TOKEN);

        assertThat(response.getHeader(HttpHeaders.SET_COOKIE))
                .endsWith("; Secure; HttpOnly; SameSite=Lax");
    }

    @Test
    void clearingMakesTheBrowserForgetTheToken() {
        SessionCookie.clear(request, response);

        assertThat(response.getHeader(HttpHeaders.SET_COOKIE))
                .isEqualTo(
                        "postfly_session=; Path=/; Max-Age=0;"
                                + " Expires=Thu, 1 Jan 1970 00:00:00 GMT; HttpOnly; SameSite=Lax");
    }

    /** A browser deletes a cookie only if the attributes are the ones it was set with. */
    @Test
    void clearingOverHttpsNamesTheSameCookieAsSettingDid() {
        request.setSecure(true);

        SessionCookie.clear(request, response);

        assertThat(response.getHeader(HttpHeaders.SET_COOKIE))
                .startsWith("postfly_session=; Path=/; Max-Age=0;")
                .endsWith("; Secure; HttpOnly; SameSite=Lax");
    }

    /** A response that set the cookie twice would leave it to the browser which one counts. */
    @Test
    void whatIsWrittenLastReplacesWhatWasWrittenBefore() {
        SessionCookie.clear(request, response);
        SessionCookie.set(request, response, TOKEN);

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .singleElement()
                .asString()
                .startsWith("postfly_session=" + TOKEN + "; Path=/; Max-Age=2592000;");

        SessionCookie.clear(request, response);

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .singleElement()
                .asString()
                .startsWith("postfly_session=; Path=/; Max-Age=0;");
    }

    @Test
    void cookiesOfOthersStayInTheResponse() {
        response.addHeader(HttpHeaders.SET_COOKIE, "XSRF-TOKEN=a; Path=/; SameSite=Lax");
        response.addHeader(HttpHeaders.SET_COOKIE, "postfly_session_2=b; Path=/");
        SessionCookie.clear(request, response);
        response.addHeader(HttpHeaders.SET_COOKIE, "other=c; Path=/");

        SessionCookie.set(request, response, TOKEN);

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .hasSize(4)
                .contains(
                        "XSRF-TOKEN=a; Path=/; SameSite=Lax",
                        "postfly_session_2=b; Path=/",
                        "other=c; Path=/")
                .filteredOn(header -> header.startsWith("postfly_session="))
                .singleElement()
                .asString()
                .contains(TOKEN);
    }

    @Test
    void requestWithoutCookiesHasNoToken() {
        assertThat(SessionCookie.read(request)).isEmpty();
    }

    @Test
    void requestWithOtherCookiesHasNoToken() {
        request.setCookies(
                new Cookie("XSRF-TOKEN", "a"),
                new Cookie("postfly_session_2", "b"),
                new Cookie("POSTFLY_SESSION", "c"));

        assertThat(SessionCookie.read(request)).isEmpty();
    }

    @Test
    void tokenIsReadAsItWasSent() {
        request.setCookies(new Cookie("XSRF-TOKEN", "a"), new Cookie("postfly_session", TOKEN));

        assertThat(SessionCookie.read(request)).contains(TOKEN);
    }

    @Test
    void firstOfTwoCookiesWithTheNameIsTaken() {
        request.setCookies(
                new Cookie("postfly_session", "first"), new Cookie("postfly_session", "second"));

        assertThat(SessionCookie.read(request)).contains("first");
    }

    @Test
    void nothingIsLeftOfTheTokenInTheCookieThatClearsIt() {
        SessionCookie.set(request, response, TOKEN);
        MockHttpServletResponse cleared = new MockHttpServletResponse();

        SessionCookie.clear(request, cleared);

        assertThat(List.copyOf(cleared.getHeaders(HttpHeaders.SET_COOKIE)))
                .singleElement()
                .asString()
                .doesNotContain(TOKEN);
    }
}
