package org.postfly.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.postfly.common.ApiError;
import org.postfly.common.ApiErrorWriter;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Component;

/**
 * How the API says that it does not let a request in: {@code 401} when nobody is signed in, {@code
 * 403} when the request may not do what it asks for. Both are JSON in the form of {@link ApiError},
 * where Spring Security would send a browser to a login page.
 */
@Component
class ApiRefusals implements AuthenticationEntryPoint, AccessDeniedHandler {

    /** Someone is signed in, but may not do this. */
    static final String FORBIDDEN = "forbidden";

    static final String UNAUTHENTICATED_MESSAGE = "Sign in to use the API.";
    static final String CSRF_MESSAGE =
            "The request has no valid CSRF token. Send the value of the cookie %s in the header %s."
                    .formatted(SecurityConfig.CSRF_COOKIE, SecurityConfig.CSRF_HEADER);
    static final String FORBIDDEN_MESSAGE = "You are not allowed to do this.";

    private final ApiErrorWriter errors;

    ApiRefusals(ApiErrorWriter errors) {
        this.errors = errors;
    }

    /** Nobody is signed in. */
    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException failure)
            throws IOException {
        errors.write(
                response,
                HttpStatus.UNAUTHORIZED,
                ApiError.of(ApiError.UNAUTHENTICATED, UNAUTHENTICATED_MESSAGE));
    }

    /** The request may not do this. A missing or wrong CSRF token is told apart from the rest. */
    @Override
    public void handle(
            HttpServletRequest request, HttpServletResponse response, AccessDeniedException denial)
            throws IOException {
        ApiError error =
                denial instanceof CsrfException
                        ? ApiError.of(ApiError.CSRF_TOKEN_INVALID, CSRF_MESSAGE)
                        : ApiError.of(FORBIDDEN, FORBIDDEN_MESSAGE);
        errors.write(response, HttpStatus.FORBIDDEN, error);
    }
}
