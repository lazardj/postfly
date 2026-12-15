package org.postfly.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.postfly.common.ApiErrorResolver;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Signs a request in by its session cookie. A request without one, or with one that belongs to no
 * session, goes on as a request of nobody, and the rules decide what that may do. A request that an
 * API key let in is left as it is (see {@link ApiKeyAuthenticationFilter}).
 *
 * <p>This is not a bean on purpose: Spring Boot would put a filter bean in front of every URL, and
 * this one belongs to the API only. {@link SecurityConfig} creates it.
 */
final class SessionAuthenticationFilter extends OncePerRequestFilter {

    /** What a signed-in user may do is decided by this. Every user is an admin. */
    static final String ROLE = "ROLE_ADMIN";

    private static final List<SimpleGrantedAuthority> ADMIN =
            List.of(new SimpleGrantedAuthority(ROLE));

    private final Sessions sessions;
    private final ApiErrorResolver errors;
    private final SecurityContextRepository contexts;

    /**
     * @param contexts where Spring Security looks up who a request is signed in as. It must be the
     *     one that the rules of the API name, and it must keep nothing beyond the request.
     */
    SessionAuthenticationFilter(
            Sessions sessions, ApiErrorResolver errors, SecurityContextRepository contexts) {
        this.sessions = sessions;
        this.errors = errors;
        this.contexts = contexts;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // A request that an API key let in is a request of the holder of that key. Its cookie,
        // if it has one, counts for nothing.
        Optional<String> token =
                ApiKeyAuthenticationFilter.letInByKey(request)
                        ? Optional.empty()
                        : SessionCookie.read(request);
        if (token.isPresent()) {
            Optional<SignedIn> signedIn;
            try {
                signedIn = sessions.find(token.get());
            } catch (RuntimeException e) {
                // The database could not be asked. No controller is reached, so the error is
                // answered from here, in the form of the API.
                errors.resolveException(request, response, null, e);
                return;
            }
            if (signedIn.isPresent()) {
                signIn(signedIn.get(), request, response);
            } else {
                // The session has ended. The browser can stop sending its token.
                SessionCookie.clear(request, response);
            }
        }
        chain.doFilter(request, response);
    }

    private void signIn(
            SignedIn signedIn, HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication =
                UsernamePasswordAuthenticationToken.authenticated(signedIn, null, ADMIN);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        // Spring Security finds the user here for the rest of the request. A request that it
        // finds signed in without knowing why, it takes for a new sign-in.
        contexts.saveContext(context, request, response);
    }
}
