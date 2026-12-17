package org.postfly.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

/**
 * The cookie that carries the token of a session.
 *
 * <ul>
 *   <li>{@code HttpOnly}: no script can read it, so a script that got into the page cannot take the
 *       session elsewhere.
 *   <li>{@code SameSite=Lax}: the browser does not send it with a request that another site makes,
 *       apart from a click on a link to Postfly.
 *   <li>{@code Secure} when the request came over HTTPS: the browser then sends it over HTTPS only.
 * </ul>
 */
final class SessionCookie {

    static final String NAME = "postfly_session";

    private SessionCookie() {}

    /** Gives the browser the token, for as long as a session can last. */
    static void set(HttpServletRequest request, HttpServletResponse response, String token) {
        write(request, response, token, Sessions.LIFETIME);
    }

    /** Makes the browser forget the token. */
    static void clear(HttpServletRequest request, HttpServletResponse response) {
        write(request, response, "", Duration.ZERO);
    }

    /** What the request sent as its token, if anything. It is not checked here. */
    static Optional<String> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    private static void write(
            HttpServletRequest request, HttpServletResponse response, String value, Duration age) {
        ResponseCookie cookie =
                ResponseCookie.from(NAME, value)
                        .httpOnly(true)
                        .secure(request.isSecure())
                        .sameSite("Lax")
                        .path("/")
                        .maxAge(age)
                        .build();
        // Whatever the response said about this cookie before no longer counts. That happens
        // when the token of the request belonged to no session, which makes the filter clear the
        // cookie, and the request then signs someone in. A response must not set a cookie twice.
        List<String> otherCookies =
                response.getHeaders(HttpHeaders.SET_COOKIE).stream()
                        .filter(header -> !header.startsWith(NAME + "="))
                        .toList();
        response.setHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        otherCookies.forEach(header -> response.addHeader(HttpHeaders.SET_COOKIE, header));
    }
}
